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
      sdk = options: (pkgs.androidenv.composeAndroidPackages ({
        platformVersions = [ "35" ];
        buildToolsVersions = [ "35.0.0" ];
        cmakeVersions = [ ];
      } // options)).androidsdk;
      abi = if pkgs.stdenv.hostPlatform.isDarwin then "arm64-v8a" else "x86_64";
      mkShell = android: pkgs.mkShell {
        packages = with pkgs; [
          android
          jdk21
          actionlint
          bash
          cargo
          rustc
          curl
          perl
          python3
          resvg
          shellcheck
          zip
        ];
        ANDROID_HOME = "${android}/libexec/android-sdk";
        JAVA_HOME = pkgs.jdk21.home;
      };
    in
    {
      devShells.default = mkShell (sdk { });
      devShells.emulator = mkShell (sdk {
        includeEmulator = true;
        includeSystemImages = true;
        systemImageTypes = [ "default" ];
        abiVersions = [ abi ];
      });
    };
}
