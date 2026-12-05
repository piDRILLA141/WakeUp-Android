"""Render six original mono loops. Each arrangement has a lead, bass and quiet echo."""
from array import array
from math import exp, sin, tau
from pathlib import Path
import subprocess

RATE = 24000
OUT = Path(__file__).resolve().parents[1] / 'app/src/main/res/raw'
# MIDI score, quarter-note duration, overtone ratios, envelope attack and decay
scores = {
    'brook': ([74, 78, 81, 0, 83, 81, 78, 76], .43, [1, 2.01, 4], .045, 3.1),
    'horizon': ([57, 0, 64, 69, 68, 0, 64, 61], .70, [1, 2, 3], .19, 1.0),
    'glass': ([79, 0, 86, 83, 0, 81, 78, 0], .51, [1, 2.74, 5.41], .012, 4),
    'trail': ([62, 69, 0, 72, 74, 0, 69, 65], .30, [1, 3, 5], .018, 2.5),
    'lark': ([81, 84, 88, 0, 86, 83, 79, 0], .34, [1, 2, 4.02], .07, 2),
    'beacon': ([67, 67, 0, 74, 72, 0, 71, 74], .39, [1, 2, 3.01], .025, 1.4),
}
for name, (notes, beat, partials, attack, decay) in scores.items():
    frames = round(RATE * beat * len(notes))
    mix = [0.] * frames
    for index, note in enumerate(notes):
        if not note:
            continue
        freq = 440 * 2 ** ((note - 69) / 12)
        length = round(RATE * beat * 1.45)
        for i in range(length):
            t = i / RATE
            env = min(t / attack, 1) * min((length - i - 1) / (RATE * .06), 1) * exp(-decay * t / beat)
            phase = tau * freq * t + (.26 * sin(tau * 5 * t) if name == 'lark' else 0)
            tone = sum(sin(phase * ratio) * amp for ratio, amp in zip(partials, [1, .30, .11]))
            if index % 2 == 0:
                tone += .27 * sin(phase / 2)
            pos = round(index * beat * RATE) + i
            mix[pos % frames] += env * tone
            mix[(pos + round(RATE * beat * .75)) % frames] += .16 * env * tone
    scale = 24500 / max(abs(v) for v in mix)
    pcm = array('h', (round(v * scale) for v in mix)).tobytes()
    subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 's16le', '-ar', str(RATE), '-ac', '1',
                    '-i', 'pipe:0', '-c:a', 'libvorbis', '-q:a', '4', str(OUT / (name + '.ogg'))],
                   input=pcm, check=True)
