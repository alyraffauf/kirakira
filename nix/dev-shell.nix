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
      android = pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "35" ];
        buildToolsVersions = [ "35.0.0" ];
        cmakeVersions = [ ];
      };
    in
    {
      devShells.default = pkgs.mkShell {
        packages = with pkgs; [
          android.androidsdk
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
        ANDROID_HOME = "${android.androidsdk}/libexec/android-sdk";
        JAVA_HOME = pkgs.jdk21.home;
      };
    };
}
