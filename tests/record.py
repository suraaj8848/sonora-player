"""Records what the virtual sound card of a Windows test machine plays: python record.py <file>. 48 kHz, stereo, 16 bits, until it is ended."""
import sys, sounddevice as sd
apis = [a['name'] for a in sd.query_hostapis()]
found = [i for i, d in enumerate(sd.query_devices()) if d['max_input_channels'] >= 2 and 'CABLE Output' in d['name'] and 'WASAPI' in apis[d['hostapi']]]
if not found: print(sd.query_devices()); sys.exit('no virtual sound card')
with open(sys.argv[1], 'wb', buffering=0) as f, sd.RawInputStream(samplerate=48000, channels=2, dtype='int16', device=found[0], blocksize=480, extra_settings=sd.WasapiSettings(auto_convert=True)) as s:
    while True: f.write(s.read(480)[0])
