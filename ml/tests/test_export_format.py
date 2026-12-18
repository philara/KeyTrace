"""Format guard for the flat binaries tools/export_weights.py writes.

This module pins the documented layout with its own reader:

  SWEN: magic 'SWEN', version 1, tensor count, then per tensor
        [name_len:i32][name:utf8][ndim:i32][dims:i32...][data:f32...],
        all little-endian (export_weights.py docstring, ``write_tensors``).
  SWRF: magic 'SWRF', version 1, then flat f32 arrays each prefixed by an
        i32 size (``write_parity_fixture``).

Synthetic data is written in ``tmp_path`` by the exporter's real writers and
read back, and the committed ``swipe_encoder.bin`` / ``swipe_reference.bin``
artifacts are parsed with the same reader, so any change of the exporter's
struct packing shows up here. No checkpoint, FUTO dataset or GPU needed.
"""
import struct
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from swipe.model import SwipeEncoder, T_IN, T_OUT  # noqa: E402
from tools.export_weights import collect_tensors, write_parity_fixture, write_tensors  # noqa: E402

ML_ROOT = Path(__file__).resolve().parent.parent
ENCODER_BIN = ML_ROOT.parent / "app" / "src" / "main" / "assets" / "swipe_encoder.bin"
PARITY_FIXTURE = ML_ROOT.parent / "app" / "src" / "test" / "resources" / "swipe_reference.bin"


def _read_swem(buf):
    """Inverse of ``write_tensors``; raises (via assertions) on any layout drift."""
    magic = buf[0:4]
    version, count = struct.unpack_from("<ii", buf, 4)
    off = 12
    tensors = {}
    for _ in range(count):
        (name_len,) = struct.unpack_from("<i", buf, off)
        off += 4
        name = buf[off:off + name_len].decode("utf-8")
        off += name_len
        (ndim,) = struct.unpack_from("<i", buf, off)
        off += 4
        dims = struct.unpack_from(f"<{ndim}i", buf, off)
        off += 4 * ndim
        n = int(np.prod(dims))
        raw = buf[off:off + 4 * n]
        assert len(raw) == 4 * n, f"truncated data for tensor {name!r}"
        off += 4 * n
        tensors[name] = np.frombuffer(raw, dtype="<f4").reshape(dims).copy()
    assert off == len(buf), f"{len(buf) - off} trailing bytes after the last tensor"
    return magic, version, count, tensors


def test_swem_round_trip_synthetic(tmp_path):
    tensors = {
        "alpha": np.arange(6, dtype=np.float32).reshape(2, 3),
        "beta": np.array([1.5, -2.25], dtype=np.float32),
        "gamma": np.zeros((4, 4), dtype=np.float32),
    }
    out = tmp_path / "weights.bin"
    write_tensors(out, tensors)
    magic, version, count, parsed = _read_swem(out.read_bytes())
    assert magic == b"SWEN"
    assert version == 1
    assert count == 3
    assert set(parsed) == set(tensors)
    for name, expected in tensors.items():
        got = parsed[name]
        assert got.dtype == np.float32
        assert got.shape == expected.shape
        assert np.array_equal(got, expected)


def _read_swrf(buf):
    """Inverse of ``write_parity_fixture``: the flat float32 arrays in order."""
    assert buf[:4] == b"SWRF"
    (version,) = struct.unpack_from("<i", buf, 4)
    assert version == 1
    off = 8
    arrays = []
    while off < len(buf):
        (n,) = struct.unpack_from("<i", buf, off)
        off += 4
        assert n > 0
        raw = buf[off:off + 4 * n]
        assert len(raw) == 4 * n, "truncated float array"
        off += 4 * n
        arrays.append(np.frombuffer(raw, dtype="<f4").copy())
    assert off == len(buf), "trailing bytes after the last float array"
    return arrays


def test_swrf_round_trip_synthetic(tmp_path):
    arrays = [
        np.arange(6, dtype=np.float64).reshape(1, 2, 3),   # cast to float32 on write
        np.array([[0.5, -1.25]], dtype=np.float32),
    ]
    out = tmp_path / "nested" / "fixture.bin"
    write_parity_fixture(out, arrays)
    parsed = _read_swrf(out.read_bytes())
    assert len(parsed) == 2
    for got, expected in zip(parsed, arrays):
        assert np.array_equal(got, expected.astype(np.float32).ravel())


def test_shipped_encoder_bin_matches_documented_format():
    assert ENCODER_BIN.exists(), f"missing {ENCODER_BIN}"
    magic, version, count, tensors = _read_swem(ENCODER_BIN.read_bytes())
    assert magic == b"SWEN"
    assert version == 1
    assert count == len(tensors)
    # The exporter's own tensor list for a freshly built model: same names,
    # order and shapes as the shipped file, whatever the weights.
    expected = collect_tensors(SwipeEncoder().eval())
    assert list(tensors) == list(expected)
    for name, arr in expected.items():
        assert tensors[name].shape == arr.shape, name
    assert tensors["savgol"].shape == (3, 7)
    for name, arr in tensors.items():
        assert arr.dtype == np.float32, name
        assert all(d > 0 for d in arr.shape), name


def test_parity_fixture_matches_documented_format():
    assert PARITY_FIXTURE.exists(), f"missing {PARITY_FIXTURE}"
    sizes = [a.size for a in _read_swrf(PARITY_FIXTURE.read_bytes())]
    # main() passes write_parity_fixture exactly (xy, keys, feats, logp, gate);
    # 26 keys come from torch.rand(1, 26, 2) in export_weights.py, 8 channels
    # from TrajectoryFeatures.
    n_keys = 26
    assert len(sizes) == 5
    assert sizes == [2 * T_IN, 2 * n_keys, 8 * T_IN, T_OUT * (n_keys + 1), T_OUT]
