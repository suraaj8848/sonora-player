//! What only Windows can do: the "now playing" box with the media keys, notifications, the name of the headphones.
//! Used by `Windows.kt`. Everything here may fail without harm; the player works without it.
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicIsize, Ordering};
use std::sync::{Mutex, OnceLock, RwLock};

use jni::objects::{GlobalRef, JObject, JString, JValue};
use jni::sys::{JNI_FALSE, JNI_TRUE, jboolean, jint, jlong, jstring};
use jni::{JNIEnv, JavaVM};
use windows::Foundation::{TimeSpan, TypedEventHandler, Uri};
use windows::Media::{
    MediaPlaybackStatus, MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs, SystemMediaTransportControls as Controls,
    SystemMediaTransportControlsButton as Button, SystemMediaTransportControlsButtonPressedEventArgs,
    SystemMediaTransportControlsTimelineProperties as Timeline,
};
use windows::Storage::StorageFile;
use windows::Storage::Streams::RandomAccessStreamReference;
use windows::UI::Notifications::{ToastNotification, ToastNotificationManager, ToastTemplateType};
use windows::Win32::Devices::FunctionDiscovery::PKEY_Device_FriendlyName;
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Dwm::{DWMWA_USE_IMMERSIVE_DARK_MODE, DwmSetWindowAttribute};
use windows::Win32::Graphics::Gdi::ScreenToClient;
use windows::Win32::Media::Audio::{
    Headphones, Headset, IMMDeviceEnumerator, MMDeviceEnumerator, PKEY_AudioEndpoint_FormFactor, eMultimedia, eRender,
};
use windows::Win32::System::Com::{CLSCTX_ALL, CoCreateInstance, STGM_READ};
use windows::Win32::System::WinRT::{ISystemMediaTransportControlsInterop, RO_INIT_MULTITHREADED, RoInitialize};
use windows::Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID;
use windows::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, TME_LEAVE, TME_NONCLIENT, TRACKMOUSEEVENT, TrackMouseEvent, VK_CONTROL};
use windows::Win32::UI::HiDpi::{GetDpiForWindow, GetSystemMetricsForDpi};
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{BOOL, HSTRING, Result, factory};

/// The shortcut the installer makes carries the same name, so Windows knows whose notifications these are.
const APP: &str = "Sonora.Player";

struct Media {
    controls: Controls,
    /// The picture that is shown now, so that it is not loaded again every second.
    art: String,
}
static MEDIA: Mutex<Option<Media>> = Mutex::new(None);
static JAVA: OnceLock<(JavaVM, GlobalRef)> = OnceLock::new();

fn ready() {
    // Any thread of the JVM may call. A second call on the same thread does nothing.
    let _ = unsafe { RoInitialize(RO_INIT_MULTITHREADED) };
}

fn text(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(String::from).unwrap_or_default()
}

/// Tells the player what was pressed. See `WinMedia.press`.
fn press(what: jint, at: jlong) {
    let Some((vm, me)) = JAVA.get() else { return };
    let Ok(mut env) = vm.attach_current_thread() else { return };
    if env.call_method(me.as_obj(), "press", "(IJ)V", &[JValue::Int(what), JValue::Long(at)]).is_err() {
        let _ = env.exception_clear();
    }
}

/// What handled the messages of each window before: the window and the address.
static BEFORE: RwLock<Vec<(isize, isize)>> = RwLock::new(Vec::new());
/// The window itself. The other one in `BEFORE` is the picture that fills it.
static MAIN: AtomicIsize = AtomicIsize::new(0);
/// The height of Sonora's own title bar and the width of one of its three buttons, in pixels.
static BAR: AtomicI32 = AtomicI32::new(0);
static BUTTON: AtomicI32 = AtomicI32::new(0);
static OVER: AtomicBool = AtomicBool::new(false);

/// Tells the title bar whether the pointer is on the middle button. Windows keeps that one for its window layouts.
fn over(on: bool) {
    if OVER.swap(on, Ordering::AcqRel) != on {
        press(9, jlong::from(on));
    }
}

fn place(l: LPARAM) -> POINT {
    POINT { x: i32::from(l.0 as u16 as i16), y: i32::from((l.0 >> 16) as u16 as i16) }
}

/// How thick the edge is that changes the size.
fn edge(window: HWND) -> i32 {
    // SAFETY: only asks for numbers.
    unsafe {
        let dpi = GetDpiForWindow(window).max(96);
        GetSystemMetricsForDpi(SM_CYSIZEFRAME, dpi) + GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi)
    }
}

/// What lies at a place of the screen in Sonora's own title bar, or nothing when the place is below it.
fn part(at: POINT) -> Option<u32> {
    let main = HWND(MAIN.load(Ordering::Acquire) as *mut _);
    let (bar, button) = (BAR.load(Ordering::Acquire), BUTTON.load(Ordering::Acquire));
    let (mut p, mut r) = (at, RECT::default());
    // SAFETY: the window belongs to this program.
    let full = unsafe {
        if bar == 0 || !ScreenToClient(main, &mut p).as_bool() || GetClientRect(main, &mut r).is_err() {
            return None;
        }
        IsZoomed(main).as_bool()
    };
    if p.x < 0 || p.x >= r.right || p.y < 0 || p.y >= bar {
        return None;
    }
    let left = r.right - p.x;
    let corner = edge(main) * 2;
    Some(match p.y {
        _ if left > button && left <= button * 2 && (full || p.y >= 3) => HTMAXBUTTON,
        y if !full && y < if left <= button * 3 { 3 } else { edge(main) * 3 / 4 } => match p.x {
            x if x < corner => HTTOPLEFT,
            _ if left < corner => HTTOPRIGHT,
            _ => HTTOP,
        },
        _ if left <= button * 3 => HTCLIENT,
        _ => HTCAPTION,
    })
}

/// Hears the messages of both windows before Java does.
/// Java ignores two fingers that move sideways, does not know touchpads, and Windows would draw a title bar in a colour of its own.
unsafe extern "system" fn message(window: HWND, kind: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    let main = MAIN.load(Ordering::Acquire) == window.0 as isize;
    // SAFETY: Windows passes messages that are valid during the call.
    unsafe {
        match kind {
            WM_MOUSEHWHEEL => {
                press(6, jlong::from((w.0 >> 16) as u16 as i16));
                return LRESULT(0);
            }
            // The picture may fill the whole window. The thin edges on the other sides stay, and with them the shadow and the round corners.
            WM_NCCALCSIZE if main && w.0 != 0 && BAR.load(Ordering::Acquire) > 0 => {
                let r = &mut (*(l.0 as *mut NCCALCSIZE_PARAMS)).rgrc[0];
                let top = r.top;
                let done = DefWindowProcW(window, kind, w, l);
                // A full window is a little larger than the screen on each side.
                r.top = top + if IsZoomed(window).as_bool() { edge(window) } else { 0 };
                return done;
            }
            WM_NCHITTEST => match part(place(l)) {
                Some(p) if main => return LRESULT(p as isize),
                // The window below answers.
                Some(p) if p != HTCLIENT => return LRESULT(HTTRANSPARENT as isize),
                _ => {}
            },
            WM_NCMOUSEMOVE if main => {
                over(w.0 as u32 == HTMAXBUTTON);
                let mut t = TRACKMOUSEEVENT { cbSize: size_of::<TRACKMOUSEEVENT>() as u32, dwFlags: TME_LEAVE | TME_NONCLIENT, hwndTrack: window, dwHoverTime: 0 };
                let _ = TrackMouseEvent(&mut t);
            }
            WM_NCMOUSELEAVE if main => over(false),
            WM_NCLBUTTONDOWN | WM_NCLBUTTONDBLCLK if main && w.0 as u32 == HTMAXBUTTON => return LRESULT(0),
            WM_NCLBUTTONUP if main && w.0 as u32 == HTMAXBUTTON => {
                let _ = ShowWindow(window, if IsZoomed(window).as_bool() { SW_RESTORE } else { SW_MAXIMIZE });
                return LRESULT(0);
            }
            DM_POINTERHITTEST => touchpad::down(w.0 as u32 & 0xFFFF),
            touchpad::TICK => {
                touchpad::tick();
                return LRESULT(0);
            }
            touchpad::BEGIN => {
                touchpad::begin(window);
                return LRESULT(0);
            }
            _ => {}
        }
        let known = BEFORE.read().unwrap_or_else(|e| e.into_inner()).iter().find(|(h, _)| *h == window.0 as isize).map(|b| b.1);
        match known {
            // SAFETY: Windows gave this address for this window, and WNDPROC is that address or nothing.
            Some(old) => CallWindowProcW(std::mem::transmute::<isize, WNDPROC>(old), window, kind, w, l),
            None => DefWindowProcW(window, kind, w, l),
        }
    }
}

/// Two fingers on a touchpad, asked for in the way browsers do. Windows then says how far apart they are and how far they went.
/// A program that does not ask gets a made-up wheel instead, with a made-up Ctrl for a pinch, which nobody can tell from the real one.
/// Everything here runs on the thread of the window.
mod touchpad {
    use std::cell::{Cell, RefCell};
    use std::sync::atomic::{AtomicBool, AtomicIsize, Ordering};
    use std::time::{Duration, Instant};

    use windows::Win32::Foundation::{HWND, LPARAM, RECT, WPARAM};
    use windows::Win32::Graphics::DirectManipulation::*;
    use windows::Win32::Graphics::Dwm::DwmFlush;
    use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx};
    use windows::Win32::UI::Input::Pointer::GetPointerType;
    use windows::Win32::UI::WindowsAndMessaging::{POINTER_INPUT_TYPE, PT_TOUCHPAD, PostMessageW, WM_APP};
    use windows::core::{Ref, Result, implement};

    pub const TICK: u32 = WM_APP + 0x351;
    pub const BEGIN: u32 = WM_APP + 0x352;
    const SIZE: i32 = 1000;

    struct Pad {
        updates: IDirectManipulationUpdateManager,
        view: IDirectManipulationViewport,
        _manager: IDirectManipulationManager,
    }
    #[derive(Clone, Copy)]
    struct Hand {
        scale: f32,
        x: f32,
        y: f32,
        pinch: bool,
    }
    const STILL: Hand = Hand { scale: 1.0, x: 0.0, y: 0.0, pinch: false };
    thread_local! {
        static PAD: RefCell<Option<Pad>> = const { RefCell::new(None) };
        static HAND: Cell<Hand> = const { Cell::new(STILL) };
        static LAST: Cell<Option<Instant>> = const { Cell::new(None) };
    }
    static WINDOW: AtomicIsize = AtomicIsize::new(0);
    static BUSY: AtomicBool = AtomicBool::new(false);
    static WAITING: AtomicBool = AtomicBool::new(false);

    fn pinch(phase: i64, scale: f32) {
        super::press(8, phase << 32 | i64::from(scale.to_bits()));
    }

    #[implement(IDirectManipulationViewportEventHandler)]
    struct Fingers;
    impl IDirectManipulationViewportEventHandler_Impl for Fingers_Impl {
        fn OnViewportStatusChanged(&self, view: Ref<IDirectManipulationViewport>, now: DIRECTMANIPULATION_STATUS, _before: DIRECTMANIPULATION_STATUS) -> Result<()> {
            if now != DIRECTMANIPULATION_READY {
                return Ok(());
            }
            let h = HAND.replace(STILL);
            if h.pinch {
                pinch(2, h.scale);
            }
            // The next gesture starts from nothing again.
            if h.scale != 1.0 || h.x != 0.0 || h.y != 0.0 {
                unsafe { view.ok()?.ZoomToRect(0.0, 0.0, SIZE as f32, SIZE as f32, false) }?;
            } else {
                BUSY.store(false, Ordering::Release);
            }
            Ok(())
        }
        fn OnViewportUpdated(&self, _view: Ref<IDirectManipulationViewport>) -> Result<()> {
            Ok(())
        }
        fn OnContentUpdated(&self, _view: Ref<IDirectManipulationViewport>, content: Ref<IDirectManipulationContent>) -> Result<()> {
            let mut m = [0f32; 6];
            unsafe { content.ok()?.GetContentTransform(&mut m) }?;
            let (scale, x, y) = (m[0], m[4], m[5]);
            let mut h = HAND.get();
            if !(scale.is_finite() && scale > 0.0 && x.is_finite() && y.is_finite()) || (h.scale, h.x, h.y) == (scale, x, y) {
                return Ok(());
            }
            LAST.set(Some(Instant::now()));
            // Fingers that move together never keep quite the same distance, so a small change is no pinch yet.
            if !h.pinch && (scale - 1.0).abs() > 0.004 {
                h.pinch = true;
                pinch(0, 1.0);
            }
            if h.pinch {
                pinch(1, scale);
            } else {
                super::press(10, i64::from((x - h.x).to_bits()) << 32 | i64::from((y - h.y).to_bits()));
            }
            HAND.set(Hand { scale, x, y, ..h });
            Ok(())
        }
    }

    pub fn begin(window: HWND) {
        let made = || -> Result<Pad> {
            unsafe {
                let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
                let manager: IDirectManipulationManager = CoCreateInstance(&DirectManipulationManager, None, CLSCTX_INPROC_SERVER)?;
                let updates: IDirectManipulationUpdateManager = manager.GetUpdateManager()?;
                let view: IDirectManipulationViewport = manager.CreateViewport(None::<&IDirectManipulationFrameInfoProvider>, window)?;
                let mut wanted = DIRECTMANIPULATION_CONFIGURATION_INTERACTION;
                for more in [
                    DIRECTMANIPULATION_CONFIGURATION_TRANSLATION_X,
                    DIRECTMANIPULATION_CONFIGURATION_TRANSLATION_Y,
                    DIRECTMANIPULATION_CONFIGURATION_TRANSLATION_INERTIA,
                    DIRECTMANIPULATION_CONFIGURATION_RAILS_X,
                    DIRECTMANIPULATION_CONFIGURATION_RAILS_Y,
                    DIRECTMANIPULATION_CONFIGURATION_SCALING,
                ] {
                    wanted |= more;
                }
                view.ActivateConfiguration(wanted)?;
                view.SetViewportOptions(DIRECTMANIPULATION_VIEWPORT_OPTIONS_MANUALUPDATE)?;
                let hear: IDirectManipulationViewportEventHandler = Fingers.into();
                view.AddEventHandler(Some(window), &hear)?;
                view.SetViewportRect(&RECT { left: 0, top: 0, right: SIZE, bottom: SIZE })?;
                manager.Activate(window)?;
                view.Enable()?;
                updates.Update(None::<&IDirectManipulationFrameInfoProvider>)?;
                Ok(Pad { updates, view, _manager: manager })
            }
        };
        if let Ok(pad) = made() {
            WINDOW.store(window.0 as isize, Ordering::Release);
            PAD.set(Some(pad));
        }
    }

    /// Fingers were put on something. Only those on a touchpad are wanted.
    pub fn down(id: u32) {
        let mut kind = POINTER_INPUT_TYPE::default();
        if unsafe { GetPointerType(id, &mut kind) }.is_err() || kind != PT_TOUCHPAD {
            return;
        }
        let taken = PAD.with_borrow(|p| p.as_ref().is_some_and(|p| unsafe { p.view.SetContact(id) }.is_ok()));
        if !taken {
            return;
        }
        LAST.set(Some(Instant::now()));
        if BUSY.swap(true, Ordering::AcqRel) {
            return;
        }
        // Once per picture of the screen, for as long as something moves.
        std::thread::spawn(|| {
            while BUSY.load(Ordering::Acquire) {
                if unsafe { DwmFlush() }.is_err() {
                    std::thread::sleep(Duration::from_millis(8));
                }
                if !WAITING.swap(true, Ordering::AcqRel) {
                    let _ = unsafe { PostMessageW(Some(HWND(WINDOW.load(Ordering::Acquire) as *mut _)), TICK, WPARAM(0), LPARAM(0)) };
                }
            }
        });
    }

    pub fn tick() {
        WAITING.store(false, Ordering::Release);
        // The pad is copied out, because an update calls `Fingers` before it returns.
        let Some(updates) = PAD.with_borrow(|p| p.as_ref().map(|p| p.updates.clone())) else { return };
        let _ = unsafe { updates.Update(None::<&IDirectManipulationFrameInfoProvider>) };
        // Fingers that only rest never report an end.
        if LAST.get().is_none_or(|t| t.elapsed() > Duration::from_secs(20)) {
            BUSY.store(false, Ordering::Release);
        }
    }
}

/// The mark Windows puts on a turn of the wheel while Ctrl is down.
const WITH_CONTROL: usize = 8;

/// A pinch on a touchpad arrives as the wheel with Ctrl, but nobody holds that key, or the turns are tiny.
/// The key itself is asked for, because this window may not be the one that hears the keyboard.
/// Java would take it for scrolling, so it is taken out before the window sees it. Only this thread's messages pass here.
unsafe extern "system" fn passing(code: i32, w: WPARAM, l: LPARAM) -> LRESULT {
    if code == HC_ACTION as i32 && w.0 == PM_REMOVE.0 as usize {
        // SAFETY: for this kind of hook Windows passes a message that is valid during the call.
        let m = unsafe { &mut *(l.0 as *mut MSG) };
        if m.message == WM_MOUSEWHEEL && m.wParam.0 & WITH_CONTROL != 0 {
            let turn = (m.wParam.0 >> 16) as u16 as i16;
            if turn % 120 != 0 || unsafe { GetAsyncKeyState(i32::from(VK_CONTROL.0)) } >= 0 {
                m.message = WM_NULL;
                press(7, jlong::from(turn));
            }
        }
    }
    unsafe { CallNextHookEx(None, code, w, l) }
}

/// Puts `message` in front of a window.
fn hear(window: HWND) {
    let mut all = BEFORE.write().unwrap_or_else(|e| e.into_inner());
    if all.iter().any(|b| b.0 == window.0 as isize) {
        return;
    }
    // Known before the change, because the first message can arrive at once.
    // SAFETY: the window belongs to this program, and `message` stays loaded until the end.
    unsafe {
        let old = GetWindowLongPtrW(window, GWLP_WNDPROC);
        if old != 0 {
            all.push((window.0 as isize, old));
            drop(all);
            SetWindowLongPtrW(window, GWLP_WNDPROC, message as *const () as isize);
        }
    }
}

unsafe extern "system" fn inside(window: HWND, _: LPARAM) -> BOOL {
    hear(window);
    // SAFETY: only sends a message without contents.
    unsafe { SendMessageW(window, touchpad::BEGIN, None, None) };
    BOOL(1)
}

fn watch(window: isize) {
    if MAIN.swap(window, Ordering::AcqRel) != 0 {
        return;
    }
    let window = HWND(window as *mut _);
    // SAFETY: the window belongs to this program, and the functions stay loaded until the end.
    unsafe {
        let _ = SetWindowsHookExW(WH_GETMESSAGE, Some(passing), None, GetWindowThreadProcessId(window, None));
        hear(window);
        let _ = EnumChildWindows(Some(window), Some(inside), LPARAM(0));
    }
}

/// Sonora draws its title bar itself: its height and the width of a button in pixels, and whether the theme is dark.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_WinMedia_frame(_env: JNIEnv, _me: JObject, window: jlong, bar: jint, button: jint, dark: jboolean) {
    watch(window as isize);
    let window = HWND(window as isize as *mut _);
    let new = BAR.swap(bar, Ordering::AcqRel) != bar;
    BUTTON.store(button, Ordering::Release);
    // SAFETY: the window belongs to this program. A Windows that does not know the colour of the edge says no.
    unsafe {
        let on = BOOL::from(dark == JNI_TRUE);
        let _ = DwmSetWindowAttribute(window, DWMWA_USE_IMMERSIVE_DARK_MODE, (&raw const on).cast(), size_of::<BOOL>() as u32);
        if new {
            let _ = SetWindowPos(window, None, 0, 0, 0, 0, SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
        }
    }
}

fn start(window: isize) -> Result<Media> {
    let interop = factory::<Controls, ISystemMediaTransportControlsInterop>()?;
    let controls: Controls = unsafe { interop.GetForWindow(HWND(window as *mut _)) }?;
    controls.SetIsPlayEnabled(true)?;
    controls.SetIsPauseEnabled(true)?;
    controls.SetIsStopEnabled(true)?;
    controls.SetIsNextEnabled(true)?;
    controls.SetIsPreviousEnabled(true)?;
    controls.ButtonPressed(&TypedEventHandler::new(
        |_, e: windows::core::Ref<SystemMediaTransportControlsButtonPressedEventArgs>| {
            let what = match e.ok()?.Button()? {
                Button::Play => 1,
                Button::Pause | Button::Stop => 2,
                Button::Next => 3,
                Button::Previous => 4,
                _ => return Ok(()),
            };
            press(what, 0);
            Ok(())
        },
    ))?;
    controls.PlaybackPositionChangeRequested(&TypedEventHandler::new(
        |_, e: windows::core::Ref<PlaybackPositionChangeRequestedEventArgs>| {
            press(5, e.ok()?.RequestedPlaybackPosition()?.duration / 10_000);
            Ok(())
        },
    ))?;
    Ok(Media { controls, art: String::new() })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_WinMedia_start(env: JNIEnv, me: JObject, window: jlong) -> jboolean {
    ready();
    if let (Ok(vm), Ok(me)) = (env.get_java_vm(), env.new_global_ref(me)) {
        let _ = JAVA.set((vm, me));
    }
    watch(window as isize);
    let made = start(window as isize).ok();
    let fine = made.is_some();
    *MEDIA.lock().unwrap_or_else(|e| e.into_inner()) = made;
    if fine { JNI_TRUE } else { JNI_FALSE }
}

fn span(ms: i64) -> TimeSpan {
    TimeSpan { duration: ms.max(0) * 10_000 }
}

fn show(m: &mut Media, title: &str, artist: &str, art: &str, state: i32, at: i64, length: i64) -> Result<()> {
    m.controls.SetIsEnabled(state != 0)?;
    m.controls.SetPlaybackStatus(match state {
        0 => MediaPlaybackStatus::Closed,
        1 => MediaPlaybackStatus::Playing,
        _ => MediaPlaybackStatus::Paused,
    })?;
    let box_ = m.controls.DisplayUpdater()?;
    if state == 0 {
        m.art.clear();
        box_.ClearAll()?;
        return box_.Update();
    }
    box_.SetType(MediaPlaybackType::Music)?;
    let words = box_.MusicProperties()?;
    words.SetTitle(&HSTRING::from(title))?;
    words.SetArtist(&HSTRING::from(artist))?;
    if m.art != art {
        m.art = art.to_string();
        let picture = if art.starts_with("https://") {
            RandomAccessStreamReference::CreateFromUri(&Uri::CreateUri(&HSTRING::from(art))?).ok()
        } else if art.is_empty() {
            None
        } else {
            StorageFile::GetFileFromPathAsync(&HSTRING::from(art))
                .and_then(|f| f.join())
                .and_then(|f| RandomAccessStreamReference::CreateFromFile(&f))
                .ok()
        };
        box_.SetThumbnail(picture.as_ref())?;
    }
    box_.Update()?;
    let line = Timeline::new()?;
    line.SetStartTime(span(0))?;
    line.SetMinSeekTime(span(0))?;
    line.SetPosition(span(at.min(length)))?;
    line.SetEndTime(span(length))?;
    line.SetMaxSeekTime(span(length))?;
    m.controls.UpdateTimelineProperties(&line)
}

/// `state` is 0 for nothing, 1 for playing and 2 for paused.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_WinMedia_show(
    mut env: JNIEnv,
    _me: JObject,
    title: JString,
    artist: JString,
    art: JString,
    state: jint,
    at: jlong,
    length: jlong,
) -> jboolean {
    ready();
    let (title, artist, art) = (text(&mut env, &title), text(&mut env, &artist), text(&mut env, &art));
    let mut media = MEDIA.lock().unwrap_or_else(|e| e.into_inner());
    let fine = media.as_mut().is_some_and(|m| show(m, &title, &artist, &art, state, at, length).is_ok());
    if fine { JNI_TRUE } else { JNI_FALSE }
}

/// "headphones|name" or "other|name" for where the sound goes, or null when there is nothing.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_WinMedia_output(env: JNIEnv, _me: JObject) -> jstring {
    ready();
    let found = || -> Result<String> {
        unsafe {
            let all: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
            let about = all.GetDefaultAudioEndpoint(eRender, eMultimedia)?.OpenPropertyStore(STGM_READ)?;
            let name = about.GetValue(&PKEY_Device_FriendlyName)?.to_string();
            let form = u32::try_from(&about.GetValue(&PKEY_AudioEndpoint_FormFactor)?).unwrap_or(0) as i32;
            Ok(format!("{}|{name}", if form == Headphones.0 || form == Headset.0 { "headphones" } else { "other" }))
        }
    };
    found().ok().and_then(|s| env.new_string(s).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// Must happen before the first window opens.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_WinMedia_name(_env: JNIEnv, _me: JObject) {
    let _ = unsafe { SetCurrentProcessExplicitAppUserModelID(&HSTRING::from(APP)) };
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_WinMedia_say(mut env: JNIEnv, _me: JObject, title: JString, line: JString) -> jboolean {
    ready();
    let (title, line) = (text(&mut env, &title), text(&mut env, &line));
    let tell = || -> Result<()> {
        let xml = ToastNotificationManager::GetTemplateContent(ToastTemplateType::ToastText02)?;
        let parts = xml.GetElementsByTagName(&HSTRING::from("text"))?;
        for (i, t) in [&title, &line].into_iter().enumerate() {
            parts.Item(i as u32)?.AppendChild(&xml.CreateTextNode(&HSTRING::from(t))?)?;
        }
        ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(APP))?.Show(&ToastNotification::CreateToastNotification(&xml)?)
    };
    if tell().is_ok() { JNI_TRUE } else { JNI_FALSE }
}
