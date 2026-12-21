{ inputs, ... }:
{
  perSystem = { system, ... }:
    let
      pkgs = import inputs.nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };
      api = "35";
      abi = if pkgs.stdenv.hostPlatform.isAarch64 then "arm64-v8a" else "x86_64";
      mkShell = withEmulator:
        let
          android = pkgs.androidenv.composeAndroidPackages {
            platformVersions = [ api ];
            buildToolsVersions = [ "35.0.0" ];
            cmakeVersions = [ ];
            includeEmulator = withEmulator;
            includeSystemImages = withEmulator;
            systemImageTypes = [ "default" ];
            abiVersions = [ abi ];
          };
          sdk = "${android.androidsdk}/libexec/android-sdk";
        in
        pkgs.mkShell ({
          packages = with pkgs; [
            android.androidsdk
            jdk21
            actionlint
            bash
            cargo
            rustc
            curl
            libwebp
            perl
            python3
            resvg
            shellcheck
            zip
          ];
          ANDROID_HOME = sdk;
          ANDROID_SDK_ROOT = sdk;
          JAVA_HOME = pkgs.jdk21.home;
        } // pkgs.lib.optionalAttrs withEmulator {
          KIRAKIRA_AVD_IMAGE = "system-images;android-${api};default;${abi}";
        });
    in
    {
      devShells.default = mkShell false;
      devShells.emulator = mkShell true;
    };
}
