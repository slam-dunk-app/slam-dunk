"""Start the hub: python3 -m slam_dunk_hub [--library DIR] [--app DIR] [--port N]."""

from __future__ import annotations

import argparse
import os
import signal
from pathlib import Path

from slam_dunk_hub.library import Library
from slam_dunk_hub.phones import Phones, hostname
from slam_dunk_hub.server import serve


def main() -> None:
    parser = argparse.ArgumentParser(description="The SLAM Dunk Hub: process recordings and view runs.")
    parser.add_argument("--library", type=Path, default=Path(os.environ.get("SLAM_DUNK_HUB_LIBRARY", "runs")))
    parser.add_argument("--app", type=Path, default=Path(os.environ.get("SLAM_DUNK_HUB_APP", "hub/app/dist")))
    parser.add_argument("--host", default=os.environ.get("SLAM_DUNK_HUB_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("SLAM_DUNK_HUB_PORT", "8080")))
    args = parser.parse_args()

    library = Library(args.library)
    # SLAM_DUNK_HUB_GATEWAYS: look for the phone at these addresses instead of the
    # gateways hub.sh reports (for development without hub.sh).
    fixed = os.environ.get("SLAM_DUNK_HUB_GATEWAYS")
    phones = Phones(library, hostname(), fixed.split(",") if fixed else None)
    phones.start()
    server = serve(library, phones, args.app, args.host, args.port)
    print(f"SLAM Dunk Hub ready on port {args.port} (library: {args.library})", flush=True)
    def on_sigterm(*_: object) -> None:
        raise KeyboardInterrupt  # docker stop sends SIGTERM: stop as on Ctrl-C

    signal.signal(signal.SIGTERM, on_sigterm)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        library.shutdown()


if __name__ == "__main__":
    main()
