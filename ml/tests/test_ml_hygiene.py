"""CPU-only hygiene tests for S10 (seed reproducibility, recall@k, labels, docstrings)."""
import random
import sys
from pathlib import Path

import numpy as np
import torch

ML_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ML_ROOT))


def test_tune_scoring_recall_respects_k():
    from tools.tune_scoring import recall

    cands = [
        [("miss", 0.0, 0.0, 1), ("hit", -0.5, 0.0, 1)],
        [("other", 0.0, 0.0, 1), ("second", -0.2, 0.0, 1)],
    ]
    targets = ["hit", "missing"]
    # "hit" is at rank 2 (index 1), so recall@1 must be 0.0, not 0.5.
    assert recall(cands, 1, targets) == 0.0
    assert recall(cands, 2, targets) == 0.5


def test_train_seed_flag_and_reproducibility():
    from swipe.train import parse_args, seed_everything

    assert parse_args([]).seed == 0
    assert parse_args(["--seed", "123"]).seed == 123

    seed_everything(42)
    py_a = random.random()
    np_a = np.random.rand(4)
    th_a = torch.rand(4)

    seed_everything(42)
    py_b = random.random()
    np_b = np.random.rand(4)
    th_b = torch.rand(4)

    assert py_a == py_b
    assert np.array_equal(np_a, np_b)
    assert torch.equal(th_a, th_b)


def test_eval_scripts_do_not_label_default_lexicon_app35k():
    for rel in ("tools/eval_neural.py", "tools/eval_baseline.py"):
        text = (ML_ROOT / rel).read_text(encoding="utf-8")
        assert "app35k" not in text, f"{rel} still labels the default lexicon app35k"


def test_baseline_docstring_does_not_cite_missing_verify_parity():
    text = (ML_ROOT / "swipe" / "baseline.py").read_text(encoding="utf-8")
    assert "tools/verify_parity" not in text


def test_tune_scoring_pool_works_under_spawn():
    """Workers get their state from the pool initializer, not main-block globals.

    Under spawn (and forkserver) a worker re-imports the script and never runs
    its ``__main__`` block, so state set there is missing in the worker.
    """
    import multiprocessing

    from swipe.beam import BLANK, beam_search, build_trie
    from tools.tune_scoring import gather, make_pool

    trie = build_trie(["ab", "ba", "abba"], [1.0, 0.5, 0.2])
    rng = np.random.default_rng(0)
    logp = np.log(rng.dirichlet(np.ones(BLANK + 1), size=(3, 8))).astype(np.float32)

    with make_pool(2, logp, trie, 5, ctx=multiprocessing.get_context("spawn")) as pool:
        got = gather(pool, len(logp), 0.2, 1.0)

    want = [beam_search(lp, trie, beam_width=5, return_candidates=True,
                        gamma_prune=0.2, beta_prune=1.0) for lp in logp]
    assert got == want
    assert any(got)


def test_beam_constants_match_the_app():
    """swipe/beam.py and SwipeConstants.kt each hold the tuned beam constants.

    tools/tune_scoring.py prints new values for both; this catches one side
    being updated without the other.
    """
    import re

    from swipe import beam

    kt = (ML_ROOT.parent / "app" / "src" / "main" / "java" / "io" / "github"
          / "xxparthparekhxx" / "composekeyboard" / "input" / "swipe"
          / "SwipeConstants.kt").read_text(encoding="utf-8")
    kotlin = {m[1]: float(m[2]) for m in
              re.finditer(r"const val (\w+) = (-?[\d.]+)f?\b", kt)}
    shared = ("GAMMA_PRUNE", "BETA_PRUNE", "GAMMA_SCORE", "LAMBDA_FREQ", "BETA_LEN")
    missing = [n for n in shared if n not in kotlin]
    assert not missing, f"SwipeConstants.kt no longer defines {missing}"
    drift = {n: (getattr(beam, n), kotlin[n]) for n in shared
             if getattr(beam, n) != kotlin[n]}
    assert not drift, f"beam.py and SwipeConstants.kt disagree (python, kotlin): {drift}"

    # The constants are only right for the beam width they were tuned at.
    tune = (ML_ROOT / "tools" / "tune_scoring.py").read_text(encoding="utf-8")
    m = re.search(r'"--beam", type=int, default=(\d+)', tune)
    assert m, "tune_scoring.py --beam default not found"
    assert int(m[1]) == kotlin["BEAM_WIDTH"], (
        f"tune_scoring.py tunes at beam {m[1]}, the app decodes at {kotlin['BEAM_WIDTH']:g}")
