package app.thoughts.mobile.modules.authenticator;

import app.thoughts.mobile.core.connection.*;
import com.jcraft.jsch.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Restricted binary SSH transfer for encrypted document scan blobs over myserver-transfer-v1. */
final class VaultMediaTransfer implements AutoCloseable {

  static final int CHUNK = 4 * 1024 * 1024;
  private volatile Session session;
  private volatile boolean closed;

  VaultMediaTransfer(ServerProfile profile) throws Exception {
    try {
      session = SshConnection.open(profile, null, DeviceAccess.key());
      session.setServerAliveInterval(15000);
    } catch (JSchException e) {
      throw SshConnection.failure(e, false);
    }
  }

  private ChannelExec channel() throws Exception {
    if (closed || session == null || !session.isConnected())
      throw new InterruptedIOException("传输连接已关闭");
    ChannelExec channel = (ChannelExec) session.openChannel("exec");
    channel.setCommand("myserver-transfer-v1");
    channel.setPty(false);
    channel.setAgentForwarding(false);
    return channel;
  }

  void upload(String cipherSha256, byte[] blob) throws Exception {
    int total = blob.length;
    int offset = 0;
    while (offset < total) {
      int len = Math.min(CHUNK, total - offset);
      ChannelExec channel = channel();
      try {
        channel.setInputStream(null);
        OutputStream out = channel.getOutputStream();
        InputStream in = channel.getInputStream();
        channel.connect(10000);
        writeHeader(
            out,
            new JSONObject()
                .put("op", "vault-media-upload")
                .put("id", cipherSha256)
                .put("size", total)
                .put("offset", offset)
                .put("length", len));
        JSONObject ready = body(readHeader(in));
        if (ready.getInt("offset") != offset) throw new IOException("媒体上传进度异常");
        out.write(blob, offset, len);
        out.flush();
        JSONObject ack = body(readHeader(in));
        if (ack.getInt("offset") != offset + len) throw new IOException("媒体块上传未确认");
        offset += len;
      } catch (JSchException e) {
        throw SshConnection.failure(e, false);
      } finally {
        channel.disconnect();
      }
    }
  }

  byte[] download(String cipherSha256, int expectedSize) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream(expectedSize);
    int offset = 0;
    while (offset < expectedSize) {
      int len = Math.min(CHUNK, expectedSize - offset);
      ChannelExec channel = channel();
      try {
        channel.setInputStream(null);
        OutputStream cmdOut = channel.getOutputStream();
        InputStream in = channel.getInputStream();
        channel.connect(10000);
        writeHeader(
            cmdOut,
            new JSONObject()
                .put("op", "vault-media-download")
                .put("id", cipherSha256)
                .put("offset", offset)
                .put("length", len));
        JSONObject info = body(readHeader(in));
        if (info.getInt("length") != len || info.getInt("size") != expectedSize)
          throw new IOException("媒体长度异常");
        byte[] buf = new byte[65536];
        int remaining = len;
        while (remaining > 0) {
          int n = in.read(buf, 0, Math.min(buf.length, remaining));
          if (n < 0) throw new EOFException("媒体下载不完整");
          out.write(buf, 0, n);
          remaining -= n;
        }
        offset += len;
      } catch (JSchException e) {
        throw SshConnection.failure(e, false);
      } finally {
        channel.disconnect();
      }
    }
    return out.toByteArray();
  }

  JSONObject recognizeDocument(byte[] jpegBytes) throws Exception {
    ChannelExec channel = channel();
    try {
      channel.setInputStream(null);
      OutputStream out = channel.getOutputStream();
      InputStream in = channel.getInputStream();
      channel.connect(10000);
      writeHeader(
          out, new JSONObject().put("op", "vault-doc-ocr").put("length", jpegBytes.length));
      JSONObject ready = body(readHeader(in));
      if (ready.getInt("offset") != 0) throw new IOException("识别传输状态异常");
      out.write(jpegBytes);
      out.flush();
      JSONObject reply = body(readHeader(in));
      return reply.getJSONObject("parsed");
    } catch (JSchException e) {
      throw SshConnection.failure(e, false);
    } finally {
      channel.disconnect();
    }
  }

  private static void writeHeader(OutputStream out, JSONObject value) throws IOException {
    out.write((value.toString() + "\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
  }

  private static JSONObject readHeader(InputStream in) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    int b;
    while ((b = in.read()) != -1) {
      if (b == '\n') break;
      bytes.write(b);
      if (bytes.size() > 65536) throw new IOException("响应头过大");
    }
    if (bytes.size() == 0) throw new EOFException("传输通道提前关闭");
    return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
  }

  private static JSONObject body(JSONObject envelope) throws Exception {
    int status = envelope.getInt("status");
    JSONObject body = envelope.getJSONObject("body");
    if (status < 200 || status >= 300)
      throw new ConnectionFailure(status, body.optString("error", "请求失败"));
    return body;
  }

  public void close() {
    closed = true;
    Session current = session;
    session = null;
    if (current != null) current.disconnect();
  }
}
