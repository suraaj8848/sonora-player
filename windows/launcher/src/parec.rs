//! For tests only: writes everything this PC plays to standard output, as 48 kHz, 16 bit, stereo.
use std::io::Write;
use std::time::{Duration, Instant};
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::{CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx};

fn main() -> windows::core::Result<()> {
    unsafe {
        CoInitializeEx(None, COINIT_MULTITHREADED).ok()?;
        let all: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
        let client: IAudioClient = all.GetDefaultAudioEndpoint(eRender, eConsole)?.Activate(CLSCTX_ALL, None)?;
        let f = WAVEFORMATEX { wFormatTag: 1, nChannels: 2, nSamplesPerSec: 48000, nAvgBytesPerSec: 192_000, nBlockAlign: 4, wBitsPerSample: 16, cbSize: 0 };
        let flags = AUDCLNT_STREAMFLAGS_LOOPBACK | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY;
        client.Initialize(AUDCLNT_SHAREMODE_SHARED, flags, 2_000_000, 0, &f, None)?;
        let tape: IAudioCaptureClient = client.GetService()?;
        client.Start()?;
        let (from, mut frames, mut out) = (Instant::now(), 0u64, std::io::stdout().lock());
        loop {
            std::thread::sleep(Duration::from_millis(5));
            let mut some = false;
            while tape.GetNextPacketSize()? > 0 {
                let (mut data, mut n, mut flags) = (std::ptr::null_mut(), 0, 0);
                tape.GetBuffer(&mut data, &mut n, &mut flags, None, None)?;
                let quiet = vec![0u8; n as usize * 4];
                let b = if flags & AUDCLNT_BUFFERFLAGS_SILENT.0 as u32 != 0 { &quiet[..] } else { std::slice::from_raw_parts(data, n as usize * 4) };
                let gone = out.write_all(b).is_err();
                tape.ReleaseBuffer(n)?;
                if gone { return Ok(()); }
                frames += n as u64;
                some = true;
            }
            // While nothing plays, Windows says nothing. That is silence, and belongs on the tape.
            let due = from.elapsed().as_millis() as u64 * 48;
            if !some && due > frames + 4800 {
                if out.write_all(&vec![0u8; (due - frames) as usize * 4]).is_err() { return Ok(()); }
                frames = due;
            }
            if out.flush().is_err() { return Ok(()); }
        }
    }
}
