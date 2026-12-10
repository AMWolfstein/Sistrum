"""Deterministic analyzer input signals. Usage: python3 signals.py <folder>. Locked at planning."""
import array, math, pathlib, sys, wave

RATE, SECONDS = 44100, 12


def tone(hz, level):
    return lambda n: (level * math.sin(2 * math.pi * hz * n / RATE),) * 2


def clicks(bpm):
    period = round(RATE * 60 / bpm)
    return lambda n: ((0.8 * (1 - (n % period) / 441) if n % period < 441 else 0.0),) * 2


def noise():
    state = [1]

    def sample(_):
        state[0] = (1103515245 * state[0] + 12345) % 2147483648
        return (0.5 * (state[0] / 1073741824 - 1),) * 2
    return sample


def sweep(n):
    t = n / RATE
    return (0.5 * math.sin(2 * math.pi * (50 * t + (8000 - 50) * t * t / (2 * SECONDS))),) * 2


def antiphase(n):
    value = 0.5 * math.sin(2 * math.pi * 440 * n / RATE)
    return (value, -value)


def steps(n):
    return tone(440, (0.05, 0.5, 0.2)[min(2, n // (RATE * 4))])(n)


SIGNALS = {
    'silence': lambda: (lambda n: (0.0, 0.0)),
    'sine440': lambda: tone(440, 0.5),
    'fullscale1k': lambda: tone(1000, 1.0),
    'clicks100': lambda: clicks(100),
    'clicks128': lambda: clicks(128),
    'noise': noise,
    'sweep': lambda: sweep,
    'antiphase': lambda: antiphase,
    'levelsteps': lambda: steps,
}


def write(folder):
    folder = pathlib.Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    for name, make in SIGNALS.items():
        sample, data = make(), array.array('h')
        for n in range(RATE * SECONDS):
            data.extend(max(-32768, min(32767, round(v * 32767))) for v in sample(n))
        if sys.byteorder == 'big':
            data.byteswap()
        with wave.open(str(folder / f'{name}.wav'), 'wb') as out:
            out.setnchannels(2)
            out.setsampwidth(2)
            out.setframerate(RATE)
            out.writeframes(data.tobytes())


if __name__ == '__main__':
    write(sys.argv[1])
