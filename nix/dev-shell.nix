{ inputs, ... }:
{
  perSystem = { system, ... }:
    let
      pkgs = import inputs.nixpkgs {
        inherit system;
        overlays = [ inputs.rust-overlay.overlays.default ];
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };
      api = "35";
      ndk = "28.2.13676358";
      rust = pkgs.rust-bin.stable."1.95.0".minimal.override {
        extensions = [ "rustfmt" "clippy" ];
        targets = [
          "aarch64-linux-android"
          "armv7-linux-androideabi"
          "aarch64-unknown-linux-musl"
          "i686-linux-android"
          "x86_64-linux-android"
        ];
      };
      abi = if pkgs.stdenv.hostPlatform.isAarch64 then "arm64-v8a" else "x86_64";
      mkShell = withEmulator:
        let
          android = pkgs.androidenv.composeAndroidPackages {
            toolsVersion = null;
            platformVersions = [ api ];
            buildToolsVersions = [ "35.0.0" ];
            includeNDK = true;
            ndkVersion = ndk;
            cmakeVersions = [ ];
            includeEmulator = withEmulator;
            includeSystemImages = withEmulator;
            systemImageTypes = [ "default" ];
            abiVersions = [ abi ];
          };
          # Only ndk-build's wrapper needs a JDK. Cargo invokes Clang directly.
          # Keep nixpkgs' Linux ELF fixups when installing the toolchain.
          toolchain = android.ndk-bundle.override {
            deployAndroidPackage = args: android.deployAndroidPackage (
              removeAttrs args [ "patchOsAgnostic" ] // {
                patchInstructions = ''
                  ln -s "$PWD" "$out/libexec/android-sdk/ndk-bundle"
                  patchShebangs toolchains
                '' + pkgs.lib.optionalString pkgs.stdenv.hostPlatform.isLinux
                  # Older nixpkgs misspells patchElfBinaries.
                  (args.patchElfBinaries or args.patchElfBnaries or "");
              }
            );
          };
          # androidsdk would pull in sdkmanager, avdmanager and their JVM.
          sdk = pkgs.runCommand "kirakira-android-sdk" { } ''
            mkdir -p "$out"
            cd "$out"
            ln -s ${android.platform-tools}/libexec/android-sdk/platform-tools .
            ln -s ${builtins.head android.build-tools}/libexec/android-sdk/build-tools .
            ln -s ${builtins.head android.platforms}/libexec/android-sdk/platforms .
            ln -s ${toolchain}/libexec/android-sdk/ndk .
            ${pkgs.lib.optionalString withEmulator ''
              ln -s ${android.emulator}/libexec/android-sdk/{emulator,system-images} .
            ''}
          '';
        in
        pkgs.mkShell ({
          packages = with pkgs; [
            android.platform-tools
            openssl
            actionlint
            bash
            rust
            curl
            libwebp
            python3
            resvg
            shellcheck
            zip
          ] ++ lib.optional withEmulator android.emulator;
          ANDROID_HOME = sdk;
          ANDROID_NDK_HOME = "${sdk}/ndk/${ndk}";
          ANDROID_SDK_ROOT = sdk;
          shellHook = ''
            # Resolve profile symlinks to find mbx's optional Nix shim.
            # Move it ahead of the pinned Cargo, including on nested shell entry.
            if mbx_bin=$(type -P mbx) && mbx_bin=$(realpath "$mbx_bin"); then
              mbx_shim="''${mbx_bin%/bin/mbx}/libexec/mbx"
              if [[ -f "$mbx_shim/cargo" && -x "$mbx_shim/cargo" ]]; then
                mbx_path=":$PATH:"
                mbx_path=''${mbx_path//":$mbx_shim:"/:}
                export PATH="$mbx_shim''${mbx_path%:}"
              fi
            fi
            unset mbx_bin mbx_shim mbx_path
          '';
        } // pkgs.lib.optionalAttrs withEmulator {
          KIRAKIRA_AVD_IMAGE = "system-images;android-${api};default;${abi}";
        });
    in
    {
      devShells.default = mkShell false;
      devShells.emulator = mkShell true;
    };
}
