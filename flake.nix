# Optional development shell with every tool this repository needs, at pinned
# versions. Nix is not required: the READMEs list the same tools for installing
# by hand. Libraries stay pinned by each ecosystem's own lock file (Gradle
# version catalog, design/package-lock.json, uv.lock), which this shell uses
# unchanged. ROS and the SLAM backends run in Docker and aren't covered here.
#
#   nix develop        # or `direnv allow` once, with nix-direnv
{
  description = "Development shell for the smartphone SLAM project";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs =
    { self, nixpkgs }:
    let
      systems = [
        "x86_64-linux"
        "aarch64-linux"
        "aarch64-darwin"
      ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f system);
    in
    {
      devShells = forAllSystems (
        system:
        let
          pkgs = import nixpkgs {
            inherit system;
            # The Android SDK is unfree and needs its licence accepted.
            config = {
              allowUnfree = true;
              android_sdk.accept_license = true;
            };
          };
          inherit (pkgs) lib stdenv;

          # Google ships the SDK's build tools for x86-64 Linux and macOS only.
          hasAndroid = system != "aarch64-linux";

          # android/: compileSdk 37; build-tools 36.0.0 is what AGP 9.5 uses by
          # default (a read-only SDK can't install it on demand).
          android = pkgs.androidenv.composeAndroidPackages {
            platformVersions = [ "37.0" ];
            buildToolsVersions = [ "36.0.0" ];
            includeEmulator = false;
            includeSystemImages = false;
            includeNDK = false;
          };
          androidHome = "${android.androidsdk}/libexec/android-sdk";

          jdk = pkgs.jdk21;
          python = pkgs.python312;
        in
        {
          default = pkgs.mkShellNoCC {
            packages = [
              jdk # android/ (Gradle itself comes from the wrapper)
              pkgs.nodejs_24 # design/
              pkgs.ffmpeg-headless.bin # design/: npm run videos
              python # Python tools, through uv
              pkgs.uv
            ]
            ++ lib.optionals hasAndroid [
              android.androidsdk
              android.platform-tools # adb
            ]
            # design/: smoke test, stills and videos. nixpkgs builds Chromium for Linux only;
            # on macOS the tools find an installed Chrome or use Playwright's.
            ++ lib.optionals stdenv.hostPlatform.isLinux [ pkgs.chromium ];

            JAVA_HOME = jdk.home;

            # uv uses this shell's Python instead of downloading one.
            UV_PYTHON = "${python}/bin/python3";
            UV_PYTHON_DOWNLOADS = "never";
            # The wheels uv installs (PyAV, NumPy) link to the system's libstdc++ and zlib,
            # which a Nix Python doesn't search for.
            LD_LIBRARY_PATH = lib.optionalString stdenv.hostPlatform.isLinux (
              lib.makeLibraryPath [
                stdenv.cc.cc.lib
                pkgs.zlib
              ]
            );

            CHROMIUM = lib.optionalString stdenv.hostPlatform.isLinux "${pkgs.chromium}/bin/chromium";

            shellHook =
              lib.optionalString hasAndroid ''
                export ANDROID_HOME=${androidHome}
                export ANDROID_SDK_ROOT=$ANDROID_HOME
              ''
              # AGP downloads its own aapt2, a generic Linux binary. NixOS runs that only with
              # nix-ld; without it, use the SDK's aapt2, which nixpkgs patches.
              + lib.optionalString (hasAndroid && stdenv.hostPlatform.isLinux) ''
                if [ -e /etc/NIXOS ] && [ -z "''${NIX_LD:-}" ]; then
                  export GRADLE_OPTS="''${GRADLE_OPTS:-} -Dorg.gradle.project.android.aapt2FromMavenOverride=$ANDROID_HOME/build-tools/36.0.0/aapt2"
                fi
              '';
          };
        }
      );
    };
}
