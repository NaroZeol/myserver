package app.thoughts.mobile.modules.authenticator;

import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.List;

/** Scoped provider strictly for transient camera captures and watermarked scan exports. */
public final class VaultFileProvider extends ContentProvider {

  public static Uri captureUri(Context context, File file) {
    return new Uri.Builder()
        .scheme("content")
        .authority(context.getPackageName() + ".authenticator.files")
        .appendPath("capture")
        .appendPath(file.getName())
        .build();
  }

  public static Uri exportUri(Context context, File file) {
    return new Uri.Builder()
        .scheme("content")
        .authority(context.getPackageName() + ".authenticator.files")
        .appendPath("export")
        .appendPath(file.getName())
        .build();
  }

  private File resolve(Uri uri, boolean allowWrite) throws FileNotFoundException {
    Context ctx = getContext();
    if (ctx == null
        || !"content".equals(uri.getScheme())
        || !(ctx.getPackageName() + ".authenticator.files").equals(uri.getAuthority())
        || uri.getQuery() != null
        || uri.getFragment() != null) {
      throw new FileNotFoundException("无效文件地址");
    }
    List<String> segs = uri.getPathSegments();
    if (segs.size() != 2) throw new FileNotFoundException("无效文件地址");
    String folder = segs.get(0);
    String name = segs.get(1);
    if (!("capture".equals(folder) || (!allowWrite && "export".equals(folder))))
      throw new FileNotFoundException("不允许访问该目录");
    if (!name.matches("[a-f0-9-]{36}\\.jpg"))
      throw new FileNotFoundException("无效文件名");
    File dir = new File(VaultMediaStore.tempDir(ctx), folder);
    if (allowWrite && !dir.exists()) dir.mkdirs();
    return new File(dir, name);
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public String getType(Uri uri) {
    try {
      resolve(uri, false);
      return "image/jpeg";
    } catch (Exception e) {
      return null;
    }
  }

  @Override
  public Cursor query(
      Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
    try {
      File target = resolve(uri, false);
      String[] cols =
          projection == null
              ? new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
              : projection;
      MatrixCursor cursor = new MatrixCursor(cols);
      Object[] row = new Object[cols.length];
      for (int i = 0; i < cols.length; i++) {
        if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = "document-scan.jpg";
        else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = target.length();
      }
      cursor.addRow(row);
      return cursor;
    } catch (Exception e) {
      throw new IllegalArgumentException("文件不可用", e);
    }
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    boolean write = mode != null && mode.contains("w");
    File target = resolve(uri, write);
    if (!write && !target.isFile()) throw new FileNotFoundException("文件不存在");
    return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode));
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int delete(Uri uri, String selection, String[] selectionArgs) {
    return 0;
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
    return 0;
  }
}
