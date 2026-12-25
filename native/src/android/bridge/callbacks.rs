//! One signature for each Android override. The device crate exports the JNI
//! functions and the host tool declares the corresponding native methods.
//! Keep the instrumentation entry points out of the launcher.

macro_rules! common {
    ($bind:ident) => {
        $bind! {
            "moe.shizuku.api.BinderContainer" {
                "writeToParcel"(android.os.Parcel, int) => providers::write;
            }
            "moe.shizuku.api.BinderContainer$Creator" {
                "createFromParcel"(android.os.Parcel) -> JObject => providers::read;
                "newArray"(int) -> [JObject] => providers::array;
            }
            "town.aly.kirakira.RomProvider" {
                "getType"(android.net.Uri) -> JString => providers::mime;
                "query"(android.net.Uri, [JString], JString, [JString], JString) -> "android.database.Cursor" => providers::query;
                "openFile"(android.net.Uri, JString) -> "android.os.ParcelFileDescriptor" => providers::open;
            }
            "town.aly.kirakira.Header" {
                "onHeaderDecoded"(android.graphics.ImageDecoder, android.graphics.ImageDecoder::ImageInfo, android.graphics.ImageDecoder::Source) => media::header;
            }
        }
    };
}
pub(crate) use common;

macro_rules! launcher {
    ($bind:ident) => {
        $bind! {
            "town.aly.kirakira.TaskSnapshotHelper" {
                static "main"([JString]) => management::tasks::main;
            }
            "town.aly.kirakira.Host" {
                "onCreate"(android.os.Bundle) => activity::create;
                "onStart"() => activity::start;
                "onResume"() => activity::resume;
                "onPause"() => activity::pause;
                "onStop"() => activity::stop;
                "onDestroy"() => activity::destroy;
                "onEnterAnimationComplete"() => activity::entered;
                "onWindowFocusChanged"(bool) => activity::focus;
                "onConfigurationChanged"(android.content.res.Configuration) => activity::configuration;
                "onNewIntent"(android.content.Intent) => activity::intent;
                "onBackPressed"() => activity::back;
                "onSaveInstanceState"(android.os.Bundle) => activity::save;
                "onActivityResult"(int, int, android.content.Intent) => activity::result;
                "onTrimMemory"(int) => activity::trim;
                "dispatchKeyEvent"(android.view.KeyEvent) -> bool => view::activity_key;
                "dispatchGenericMotionEvent"(android.view.MotionEvent) -> bool => view::activity_motion;
            }
            "town.aly.kirakira.Screen" {
                "dispatchKeyEvent"(android.view.KeyEvent) -> bool => view::screen_key;
                "dispatchGenericMotionEvent"(android.view.MotionEvent) -> bool => view::screen_motion;
            }
            "town.aly.kirakira.Board" {
                "onDraw"(android.graphics.Canvas) => view::draw;
                "onTouchEvent"(android.view.MotionEvent) -> bool => view::touch;
                "onKeyDown"(int, android.view.KeyEvent) -> bool => view::down;
                "onKeyUp"(int, android.view.KeyEvent) -> bool => view::up;
                "onGenericMotionEvent"(android.view.MotionEvent) -> bool => view::motion;
                "dispatchHoverEvent"(android.view.MotionEvent) -> bool => view::hover;
                "getAccessibilityNodeProvider"() -> "android.view.accessibility.AccessibilityNodeProvider" => view::provider;
            }
            "town.aly.kirakira.Overlay" {
                "onDraw"(android.graphics.Canvas) => view::draw_overlay;
            }
            "town.aly.kirakira.Access" {
                "createAccessibilityNodeInfo"(int) -> "android.view.accessibility.AccessibilityNodeInfo" => view::node;
                "performAction"(int, int, android.os.Bundle) -> bool => view::action;
                "findFocus"(int) -> "android.view.accessibility.AccessibilityNodeInfo" => view::focus;
            }
            "town.aly.kirakira.Editor" {
                "afterTextChanged"(android.text.Editable) => view::changed;
                "onEditorAction"(android.widget.TextView, int, android.view.KeyEvent) -> bool => view::submit;
            }
            "town.aly.kirakira.Job" {
                "run"() => listeners::job;
            }
            "town.aly.kirakira.Displays" {
                "onDisplayAdded"(int) => listeners::displays;
                "onDisplayRemoved"(int) => listeners::displays;
                "onDisplayChanged"(int) => listeners::layout;
            }
            "town.aly.kirakira.Packages" {
                "onPackageAdded"(JString, android.os.UserHandle) => listeners::package;
                "onPackageRemoved"(JString, android.os.UserHandle) => listeners::package;
                "onPackageChanged"(JString, android.os.UserHandle) => listeners::package;
                "onPackagesAvailable"([JString], android.os.UserHandle, bool) => listeners::packages;
                "onPackagesUnavailable"([JString], android.os.UserHandle, bool) => listeners::packages;
            }
            "town.aly.kirakira.Brightness" {
                "onChange"(bool) => listeners::brightness;
            }
            "town.aly.kirakira.Connectivity" {
                "onCapabilitiesChanged"(android.net.Network, android.net.NetworkCapabilities) => listeners::capabilities;
                "onLost"(android.net.Network) => listeners::lost;
            }
            "town.aly.kirakira.Receiver" {
                "onReceive"(android.content.Context, android.content.Intent) => listeners::broadcast;
            }
            "town.aly.kirakira.AudioEvents" {
                "onAudioFocusChange"(int) => listeners::audio_focus;
                "onPlaybackConfigChanged"(java.util.List) => listeners::playback;
            }
            "town.aly.kirakira.Snap" {
                "getOutline"(android.view.View, android.graphics.Outline) => media::outline;
                "onSurfaceTextureAvailable"(android.graphics.SurfaceTexture, int, int) => media::available;
                "onSurfaceTextureSizeChanged"(android.graphics.SurfaceTexture, int, int) => media::size;
                "onSurfaceTextureDestroyed"(android.graphics.SurfaceTexture) -> bool => media::destroyed;
                "onVideoSizeChanged"(android.media.MediaPlayer, int, int) => media::video_size;
                "onInfo"(android.media.MediaPlayer, int, int) -> bool => media::info;
                "onError"(android.media.MediaPlayer, int, int) -> bool => media::error;
            }
            "town.aly.kirakira.Grant" {
                "onTransact"(int, android.os.Parcel, android.os.Parcel, int) -> bool => providers::grant;
            }
            "town.aly.kirakira.ShizukuProvider" {
                "call"(JString, JString, android.os.Bundle) -> "android.os.Bundle" => providers::binder;
            }
        }
    };
}
pub(crate) use launcher;
