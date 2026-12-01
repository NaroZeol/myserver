"""Read one bounded response in a child process with a parent-enforced deadline."""
import sys
from urllib.error import HTTPError
from urllib.request import urlopen

MAX_BYTES = 1024 * 1024
NOT_FOUND = 4


def main():
    try:
        with urlopen(sys.argv[1], timeout=5) as response:
            raw = response.read(MAX_BYTES + 1)
            if len(raw) > MAX_BYTES:
                return 1
    except HTTPError as error:
        return NOT_FOUND if error.code == 404 else 1
    except (OSError, ValueError):
        return 1
    sys.stdout.buffer.write(raw)
    return 0


if __name__ == '__main__':
    sys.exit(main())
