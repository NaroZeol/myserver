"""Optional HTTP endpoints on loopback. Android uses the existing SSH gateway."""
import argparse
from functools import partial
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from urllib.parse import urlsplit

from paths import database_path
from rpc import Reply, RpcError
from . import read


class GazetteHandler(BaseHTTPRequestHandler):
    def __init__(self, *args, root, **kwargs):
        self.root = root
        super().__init__(*args, **kwargs)

    def do_GET(self):
        try:
            result = read(self.root, urlsplit(self.path).path)
        except RpcError as error:
            result = Reply({'error': str(error)}, status=error.status)
        except ValueError:
            result = Reply({'error': '请求路径无效'}, status=400)
        except OSError:
            result = Reply({'error': '报刊缓存暂时不可用'}, status=503)

        content = json.dumps(result.body, ensure_ascii=False, allow_nan=False).encode('utf-8')
        self.send_response(result.status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(content)))
        for name, value in (result.headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(content)


def listener(root, port):
    return ThreadingHTTPServer(('127.0.0.1', port), partial(GazetteHandler, root=root))


def main():
    parser = argparse.ArgumentParser(description='Serve Gazette JSON on 127.0.0.1')
    parser.add_argument('--port', type=int, default=8766)
    args = parser.parse_args()
    with listener(database_path().parent, args.port) as server:
        server.serve_forever()


if __name__ == '__main__':
    main()
