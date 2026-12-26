//! Sonora.exe: starts the Java runtime that lies beside it, inside its own process. So Windows shows Sonora's name and
//! icon everywhere, and the firewall rule names Sonora and not Java.
#![windows_subsystem = "windows"]
use std::ffi::{CString, c_void};
use std::path::{Path, PathBuf};
use std::ptr::null_mut;

use jni_sys::{JNI_OK, JNI_VERSION_10, JNIEnv, JavaVM, JavaVMInitArgs, JavaVMOption, jint};
use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx, IPersistFile};
use windows::Win32::System::Com::StructuredStorage::PROPVARIANT;
use windows::Win32::System::LibraryLoader::{GetProcAddress, LoadLibraryW, SetDllDirectoryW};
use windows::Win32::Storage::EnhancedStorage::PKEY_AppUserModel_ID;
use windows::Win32::UI::Shell::{IShellLinkW, PropertiesSystem::IPropertyStore, ShellLink};
use windows::Win32::UI::WindowsAndMessaging::{MB_ICONERROR, MessageBoxW};
use windows::core::{HSTRING, Interface, s};

type Create = unsafe extern "system" fn(*mut *mut JavaVM, *mut *mut c_void, *mut c_void) -> jint;

fn fail(why: &str) -> ! {
    let text = format!("Sonora could not start: {why}\n\nInstalling it again usually helps. Your music and playlists stay.");
    unsafe { MessageBoxW(None, &HSTRING::from(text), &HSTRING::from("Sonora"), MB_ICONERROR) };
    std::process::exit(1)
}

/// The installer calls `Sonora.exe --shortcut <file.lnk>`. The name inside the shortcut is what lets Windows show
/// Sonora's notifications and its name beside the media keys.
fn shortcut(at: &str, exe: &Path) -> windows::core::Result<()> {
    unsafe {
        CoInitializeEx(None, COINIT_APARTMENTTHREADED).ok()?;
        let link: IShellLinkW = CoCreateInstance(&ShellLink, None, CLSCTX_INPROC_SERVER)?;
        link.SetPath(&HSTRING::from(exe))?;
        link.SetDescription(&HSTRING::from("Music player that syncs with your phone over Wi-Fi"))?;
        let about: IPropertyStore = link.cast()?;
        about.SetValue(&PKEY_AppUserModel_ID, &PROPVARIANT::from("Sonora.Player"))?;
        about.Commit()?;
        link.cast::<IPersistFile>()?.Save(&HSTRING::from(at), true)
    }
}

/// `Sonora.exe --prepare`, called by the installer: Java reads all classes once and writes them down in the form it
/// needs in memory. Starting then takes a fraction of the time. Without this file Sonora works as well, only slower.
const PREPARED: &str = "classes.jsa";

fn run(dir: PathBuf, args: Vec<String>) {
    let prepare = args.first().is_some_and(|a| a == "--prepare");
    let app = dir.join("app");
    let mut jars: Vec<_> = std::fs::read_dir(&app).unwrap_or_else(|_| fail("a folder is missing")).flatten().map(|f| f.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar")).collect();
    jars.sort();
    let jars: Vec<_> = jars.iter().map(|p| p.display().to_string()).collect();
    let mut options = vec![
        format!("-Djava.class.path={}", jars.join(";")),
        format!("-Dcompose.application.resources.dir={}", dir.join("resources").display()),
        format!("-Dskiko.library.path={}", app.display()),
    ];
    options.extend(std::fs::read_to_string(app.join("options.txt")).unwrap_or_default().lines().map(str::trim).filter(|l| !l.is_empty()).map(String::from));
    let prepared = app.join(PREPARED);
    if prepare {
        // Java ends the process itself when it is done. Memory settings of the app do not matter here.
        options.retain(|o| !o.starts_with("-Xm") && !o.contains("Heap") && !o.contains("SerialGC"));
        options.extend(["-Xshare:dump".into(), "-Xlog:disable".into(), "-Xlog:all=off".into(), format!("-XX:SharedClassListFile={}", app.join("classes.txt").display()), format!("-XX:SharedArchiveFile={}", prepared.display())]);
    } else if prepared.exists() {
        options.extend([format!("-XX:SharedArchiveFile={}", prepared.display()), "-Xlog:cds=off".into(), "-Xlog:cds+path=off".into()]);
    }
    // More for tests, such as another amount of memory.
    options.extend(std::env::var("SONORA_JAVA").unwrap_or_default().split_whitespace().map(String::from));
    let texts: Vec<CString> = options.into_iter().filter_map(|o| CString::new(o).ok()).collect();
    let mut list: Vec<JavaVMOption> = texts.iter().map(|t| JavaVMOption { optionString: t.as_ptr() as *mut _, extraInfo: null_mut() }).collect();
    let mut init = JavaVMInitArgs { version: JNI_VERSION_10, nOptions: list.len() as jint, options: list.as_mut_ptr(), ignoreUnrecognized: 1 };
    let bin = dir.join("runtime\\bin");
    unsafe {
        let _ = SetDllDirectoryW(&HSTRING::from(bin.as_path()));
        let lib = LoadLibraryW(&HSTRING::from(bin.join("server\\jvm.dll").as_path())).unwrap_or_else(|e| fail(&format!("Java is missing ({e})")));
        let create: Create = std::mem::transmute(GetProcAddress(lib, s!("JNI_CreateJavaVM")).unwrap_or_else(|| fail("Java is damaged")));
        let (mut vm, mut env): (*mut JavaVM, *mut JNIEnv) = (null_mut(), null_mut());
        if create(&mut vm, &mut env as *mut _ as *mut _, &mut init as *mut _ as *mut _) != JNI_OK {
            if prepare {
                std::process::exit(1);
            }
            fail("Java did not start");
        }
        let e = &**env;
        let class = |n: &str| e.FindClass.unwrap()(env, CString::new(n).unwrap().as_ptr());
        let main = class("app/sonora/player/MainKt");
        if main.is_null() {
            fail("a file is missing");
        }
        let all = e.NewObjectArray.unwrap()(env, args.len() as jint, class("java/lang/String"), null_mut());
        for (i, a) in args.iter().enumerate() {
            let wide: Vec<u16> = a.encode_utf16().collect();
            e.SetObjectArrayElement.unwrap()(env, all, i as jint, e.NewString.unwrap()(env, wide.as_ptr(), wide.len() as jint));
        }
        let start = e.GetStaticMethodID.unwrap()(env, main, c"main".as_ptr(), c"([Ljava/lang/String;)V".as_ptr());
        if start.is_null() {
            fail("a file is damaged");
        }
        e.CallStaticVoidMethodA.unwrap()(env, main, start, &jni_sys::jvalue { l: all });
        let broken = e.ExceptionCheck.unwrap()(env);
        if broken != 0 {
            e.ExceptionDescribe.unwrap()(env);
            fail("something unexpected happened");
        }
        (**vm).DestroyJavaVM.unwrap()(vm);
    }
}

fn main() {
    let exe = std::env::current_exe().unwrap_or_else(|_| fail("its folder was not found"));
    let args: Vec<String> = std::env::args_os().skip(1).map(|a| a.to_string_lossy().into_owned()).collect();
    if args.len() == 2 && args[0] == "--shortcut" {
        std::process::exit(if shortcut(&args[1], &exe).is_ok() { 0 } else { 1 });
    }
    let dir = exe.parent().map(Path::to_path_buf).unwrap_or_default();
    // Java wants a deeper stack than Windows gives the first thread.
    let _ = std::thread::Builder::new().stack_size(8 << 20).spawn(move || run(dir, args)).map(|t| t.join());
}
