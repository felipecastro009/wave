#!/usr/bin/env python3
"""
Porte fiel, para Python 3.9 stdlib, do ranqueador de recomendação do Wave no
commit 7aa5657 (branch feat/curtidas-offline):

  UserTasteProfile.compute / rankCandidates   (app/src/main/java/com/wave/music/UserTasteProfile.kt)
  DiversityEngine.selectBatch                 (app/src/main/java/com/wave/music/DiversityEngine.kt)

Objetivo: medir propriedades do algoritmo atual num mundo sintético e comparar
com variantes. Nada aqui prova satisfação de usuário real; mede-se comportamento
do ranqueador sob uma preferência latente conhecida e uma taxa de saturação
declarada.

Uso:
  python3 ranker_sim.py --seed 7 --days 90 --out results.json
"""

import argparse
import json
import math
import random
import time
from collections import Counter, defaultdict, deque

DAY_MS = 24 * 60 * 60 * 1000
# Relógio fixo: o decaimento do perfil depende do tempo, então usar o relógio
# real tornava a simulação irreprodutível de um dia para o outro.
NOW_MS = 1_700_000_000_000
GENRES = ["mpb", "rock", "gospel", "electronic", "sertanejo"]


# ---------------------------------------------------------------- mundo sintético

class World:
    """Catálogo sintético + preferência latente do ouvinte."""

    def __init__(self, seed, n_artists=300, tracks_per_artist=10):
        self.rng = random.Random(seed)
        self.tracks = []
        self.artist_genre = {}
        for a in range(n_artists):
            artist = f"artist{a:03d}"
            genre = GENRES[a % len(GENRES)]
            self.artist_genre[artist] = genre
            for t in range(tracks_per_artist):
                self.tracks.append({
                    "id": f"ytm:t{a:04d}_{t:02d}",
                    "artist": artist,
                    "genre": genre,
                    "quality": self.rng.gauss(0.0, 0.6),
                })
        self.affinity = {"mpb": 1.35, "rock": 1.10, "gospel": 0.35,
                         "electronic": -0.85, "sertanejo": 0.15}
        self.by_artist = defaultdict(list)
        for t in self.tracks:
            self.by_artist[t["artist"]].append(t)

    def utility(self, track):
        return self.affinity[track["genre"]] + 0.45 * track["quality"]


WORLD = None


def listen(track, rng, window_tracks=None, window_artists=None):
    """Converte utilidade em evento observável. Saturação cansa o ouvinte.

    O motor não vê a utilidade: só tempo tocado, razão de conclusão e skip.
    """
    u = WORLD.utility(track)
    if window_tracks is not None:
        u -= 0.40 * window_tracks.get(track["id"], 0)
    if window_artists is not None:
        u -= 0.14 * window_artists.get(track["artist"], 0)
    if u > 0.55:
        return {"completionRatio": rng.uniform(0.85, 1.0), "playedMs": 210_000,
                "skippedEarly": False}
    if u > 0.0:
        return {"completionRatio": rng.uniform(0.50, 0.72), "playedMs": 130_000,
                "skippedEarly": False}
    return {"completionRatio": rng.uniform(0.02, 0.16),
            "playedMs": rng.randint(2_000, 25_000), "skippedEarly": True}


# ---------------------------------------------------------------- perfil (porte fiel)

def decay(age_days, half_life_days):
    if age_days <= 0.0:
        return 1.0
    return math.exp(-math.log(2.0) * (age_days / half_life_days))


def event_weight(e):
    if e["skippedEarly"]:
        return -0.45
    if e["completionRatio"] >= 0.80 and e["repeated"]:
        return 1.45
    if e["completionRatio"] >= 0.80:
        return 1.05
    if e["completionRatio"] >= 0.50:
        return 0.65
    return 0.25


def hour_bucket_at(ms):
    hours = (ms // (60 * 60 * 1000)) % 24
    return int(hours // 3) % 8


def compute_profile(events, disliked=(), now_ms=None, current_hour_bucket=None,
                    short_days=7.0, long_days=180.0, track_cap=40):
    """Fiel a UserTasteProfile.compute."""
    now_ms = now_ms if now_ms is not None else int(time.time() * 1000)
    if not events:
        return {"topArtists": [], "topTracks": [], "empty": True}

    a_short, a_long, a_count, a_last = defaultdict(float), defaultdict(float), Counter(), {}
    t_short, t_long, t_count, t_last, t_artist = defaultdict(float), defaultdict(float), Counter(), {}, {}

    for e in events:
        if e["trackId"] in disliked:
            continue
        age_days = max(0.0, (now_ms - e["startedAtMs"]) / DAY_MS)
        w = event_weight(e)
        b = hour_bucket_at(e["startedAtMs"])
        boost = 1.20 if (current_hour_bucket is not None and b == current_hour_bucket) else 1.0
        sw = w * decay(age_days, short_days) * boost
        lw = w * decay(age_days, long_days)
        ak = e["artist"]
        if ak:
            a_short[ak] += sw
            a_long[ak] += lw
            a_count[ak] += 1
            a_last[ak] = max(a_last.get(ak, 0), e["startedAtMs"])
        tk = e["trackId"]
        t_short[tk] += sw
        t_long[tk] += lw
        t_count[tk] += 1
        t_last[tk] = max(t_last.get(tk, 0), e["startedAtMs"])
        if ak:
            t_artist[tk] = ak

    top_artists = sorted(
        ({"artistKey": k, "short": a_short[k], "long": a_long[k],
          "combined": a_short[k] * 0.55 + a_long[k] * 0.45,
          "playCount": a_count[k], "lastPlayedAtMs": a_last[k]} for k in a_count),
        key=lambda x: -x["combined"])[:25]

    top_tracks = sorted(
        ({"trackId": k, "artistKey": t_artist.get(k, ""), "short": t_short[k],
          "long": t_long[k], "combined": t_short[k] * 0.55 + t_long[k] * 0.45,
          "playCount": t_count[k], "lastPlayedAtMs": t_last[k]} for k in t_count),
        key=lambda x: -x["combined"])[:track_cap]

    return {"topArtists": top_artists, "topTracks": top_tracks, "empty": False}


# ---------------------------------------------------------------- ranqueamento (porte fiel)

def primary_artist_key(track):
    return track["artist"].strip().lower()


def _select_batch(scored, existing_queue, disliked, early_skipped, blocked_ids,
                  limit, cooldown):
    seen = {t["id"] for t in existing_queue}
    recent = deque(maxlen=cooldown)
    for t in existing_queue[-cooldown:]:
        recent.append(primary_artist_key(t))
    eligible = []
    for t in scored:
        if t["id"] in disliked or t["id"] in early_skipped or t["id"] in blocked_ids:
            continue
        if t["id"] in seen:
            continue
        seen.add(t["id"])
        eligible.append(t)
    remaining, selected = list(eligible), []
    while len(selected) < limit and remaining:
        chosen, fallback, fallback_age = -1, -1, 10 ** 9
        for i, t in enumerate(remaining):
            artist = primary_artist_key(t)
            if artist not in recent:
                chosen = i
                break
            age = len(recent) - 1 - list(recent)[::-1].index(artist)
            if age < fallback_age:
                fallback_age, fallback = age, i
        idx = chosen if chosen >= 0 else fallback
        if idx < 0:
            break
        picked = remaining.pop(idx)
        selected.append(picked)
        artist = primary_artist_key(picked)
        if artist and cooldown > 0:
            recent.append(artist)
    return selected


def rank_candidates(candidates, profile, existing_queue, disliked=frozenset(),
                    early_skipped=frozenset(), discovery_ratio=0.45, limit=8,
                    cooldown=4, blocked_ids=frozenset()):
    """Fiel a UserTasteProfile.rankCandidates + DiversityEngine.selectBatch."""
    if not candidates:
        return []
    artist_score = {a["artistKey"]: a["combined"] for a in profile["topArtists"]}
    max_artist = max(list(artist_score.values()) + [1.0])
    played_ids = {t["trackId"] for t in profile["topTracks"]}
    dmix = min(1.0, max(0.0, discovery_ratio))

    def score(track):
        key = primary_artist_key(track)
        familiarity = min(1.0, max(0.0, artist_score.get(key, 0.0) / max_artist))
        novelty = 0.15 if track["id"] in played_ids else 1.0
        return familiarity * (1.0 - dmix) + novelty * dmix

    scored = sorted(candidates, key=lambda t: -score(t))
    return _select_batch(scored, existing_queue, disliked, early_skipped,
                         blocked_ids, limit, cooldown)


def rank_session_aware(candidates, events, existing_queue, disliked=frozenset(),
                       early_skipped=frozenset(), discovery_ratio=0.45, limit=8,
                       cooldown=4, blocked_ids=frozenset(), session_len=20,
                       blocked_tracks=frozenset()):
    """Variante: perfil de sessão curto + coocorrência + novidade sobre todo o histórico."""
    recent = events[-session_len:]
    artist_score = defaultdict(float)
    for i, e in enumerate(recent):
        artist_score[e["artist"]] += event_weight(e) * math.exp(-0.18 * (len(recent) - i))
    played_all = {e["trackId"] for e in events
                  if not e["skippedEarly"] and e["completionRatio"] >= 0.20}
    max_artist = max(list(artist_score.values()) + [1.0])
    dmix = min(1.0, max(0.0, discovery_ratio))

    cooc = defaultdict(float)
    for i, e in enumerate(events):
        if e["skippedEarly"]:
            continue
        cooc[e["trackId"]] += 1.0
    max_cooc = max(list(cooc.values()) + [1.0])

    def score(track):
        key = primary_artist_key(track)
        familiarity = min(1.0, max(0.0, artist_score.get(key, 0.0) / max_artist))
        novelty = 0.15 if track["id"] in played_all else 1.0
        cooc_shape = min(1.0, cooc.get(track["id"], 0.0) / max_cooc)
        return (familiarity * (1.0 - dmix) + novelty * dmix) + 0.25 * cooc_shape

    scored = sorted(candidates, key=lambda t: -score(t))
    return _select_batch(scored, existing_queue, disliked, early_skipped,
                         blocked_ids | blocked_tracks, limit, cooldown)


def rank_variant(candidates, events, existing_queue, long_profile,
                 use_session=False, full_novelty=False, block_rejects=False,
                 session_weight=0.35, novelty_cap=40,
                 disliked=frozenset(), early_skipped=frozenset(),
                 discovery_ratio=0.45, limit=8, cooldown=4,
                 blocked_tracks=frozenset(), session_len=20):
    """Uma função, três interruptores — para poder ABLACIONAR em vez de empacotar.

    use_session   soma o perfil de sessão ao longo (o que a seção 09 propõe)
    full_novelty  novidade contra todo o histórico em vez do top-N (H3)
    block_rejects suprime as faixas rejeitadas recentemente
    """
    recent = events[-session_len:]
    session_score = defaultdict(float)
    if use_session:
        for i, e in enumerate(recent):
            session_score[e["artist"]] += event_weight(e) * math.exp(-0.18 * (len(recent) - i))

    long_score = {a["artistKey"]: a["combined"] for a in long_profile["topArtists"]}
    max_long = max(list(long_score.values()) + [1.0])
    max_session = max(list(session_score.values()) + [1.0])

    if full_novelty:
        played = {e["trackId"] for e in events
                  if not e["skippedEarly"] and e["completionRatio"] >= 0.20}
    else:
        played = {t["trackId"] for t in long_profile["topTracks"][:novelty_cap]}
    dmix = min(1.0, max(0.0, discovery_ratio))

    def score(track):
        key = primary_artist_key(track)
        fam_long = min(1.0, max(0.0, long_score.get(key, 0.0) / max_long))
        if use_session:
            fam_session = max(0.0, session_score.get(key, 0.0) / max_session)
            familiarity = min(1.0, (1.0 - session_weight) * fam_long + session_weight * fam_session)
        else:
            familiarity = fam_long
        novelty = 0.15 if track["id"] in played else 1.0
        return familiarity * (1.0 - dmix) + novelty * dmix

    scored = sorted(candidates, key=lambda t: -score(t))
    blocked = blocked_tracks if block_rejects else frozenset()
    return _select_batch(scored, existing_queue, disliked, early_skipped,
                         blocked, limit, cooldown)


# ---------------------------------------------------------------- simulação

def make_listener(days, seed, window_tracks, window_artists, now_ms):
    """90 dias de histórico inicial + a janela de saturação correspondente."""
    rng = random.Random(seed + 1000)
    events = []
    n_events = int(days * 45)
    t = now_ms - days * DAY_MS
    for i in range(n_events):
        step = (now_ms - t) // max(1, (n_events - i))
        t += step
        if rng.random() < 0.72:
            track = max(rng.sample(WORLD.tracks, 12), key=WORLD.utility)
        else:
            track = rng.choice(WORLD.tracks)
        obs = listen(track, rng, window_tracks, window_artists)
        events.append({
            "trackId": track["id"], "artist": track["artist"], "genre": track["genre"],
            "startedAtMs": t, "completionRatio": obs["completionRatio"],
            "playedMs": obs["playedMs"], "skippedEarly": obs["skippedEarly"],
            "repeated": bool(events) and events[-1]["trackId"] == track["id"],
        })
        window_tracks[track["id"]] += 1
        window_artists[track["artist"]] += 1
        _decay_window(window_tracks, window_artists, events, i)
    return events, n_events


_WINDOW = 50


def _decay_window(window_tracks, window_artists, events, i):
    """Mantém a janela de saturação em ~50 faixas, sem recontar o histórico inteiro."""
    if i < _WINDOW:
        return
    old = events[i - _WINDOW]
    for counter, key in ((window_tracks, old["trackId"]), (window_artists, old["artist"])):
        if counter.get(key, 0) <= 1:
            counter.pop(key, None)
        else:
            counter[key] -= 1


VARIANTS = {
    "current": {},
    "empty_profile": {},
    "novelty_full":      {"full_novelty": True},
    "session_only":      {"use_session": True},
    "rejects_only":      {"block_rejects": True},
    "bundle":            {"use_session": True, "full_novelty": True, "block_rejects": True},
    "bundle_no_session": {"full_novelty": True, "block_rejects": True},
}

DRIFTED_TASTE = {"mpb": -0.10, "rock": 0.10, "gospel": 0.20,
                 "electronic": 1.30, "sertanejo": 0.60}


def simulate(days, seed, discover_ratio=0.45, ranker="current",
             top_n_novelty=40, drift_at=None):
    now_ms = NOW_MS
    window_tracks, window_artists = Counter(), Counter()
    events, n_events = make_listener(days, seed, window_tracks, window_artists, now_ms)

    # Âncoras fixas, tiradas do histórico inicial: o pool de candidatos não depende
    # da fila servida, então todas as variantes recebem o mesmo material.
    hist_rng = random.Random(seed + 3000)
    anchors = [{"id": e["trackId"], "artist": e["artist"]} for e in
               hist_rng.sample(events, 3)]

    def candidates_for(seed_track, crng):
        seed_genre = WORLD.artist_genre[seed_track["artist"]]
        neighbours = [a for a in WORLD.artist_genre if WORLD.artist_genre[a] == seed_genre]
        crng.shuffle(neighbours)
        picks = neighbours[:12]
        if crng.random() < 0.40:
            others = [a for a in WORLD.artist_genre if a not in set(picks)]
            crng.shuffle(others)
            picks += others[:6]
        out = []
        for a in picks:
            out.extend(WORLD.by_artist[a][:3])
        crng.shuffle(out)
        return out

    queue = []
    m = {"skips": 0, "completes": 0, "partials": 0, "served": 0,
         "artists": Counter(), "genres": Counter(), "novel": 0, "novel_ok": 0,
         "streak": 0, "max_streak": 0}
    played_ever = {e["trackId"] for e in events}
    rejections = []
    base_affinity = dict(WORLD.affinity)
    phase_skips, phase_served = [0, 0], [0, 0]

    for round_i in range(12):
        if drift_at is not None and round_i == drift_at:
            WORLD.affinity = dict(DRIFTED_TASTE)
        phase = 0 if (drift_at is None or round_i < drift_at) else 1
        # Sorteio determinístico por rodada: mesmos candidatos e mesmo comportamento
        # simulado do ouvinte para qualquer variante — comparação pareada.
        round_rng = random.Random((seed * 1000 + round_i) & 0x7FFFFFFF)
        candidates = []
        for anchor in anchors:
            candidates.extend(candidates_for(anchor, round_rng))
        round_rng.shuffle(candidates)
        opts = VARIANTS[ranker]
        if ranker == "current":
            profile = compute_profile(events, now_ms=now_ms,
                                      current_hour_bucket=hour_bucket_at(now_ms),
                                      track_cap=top_n_novelty)
            batch = rank_candidates(candidates, profile, queue,
                                    discovery_ratio=discover_ratio, limit=8)
        elif ranker == "empty_profile":
            profile = compute_profile([], now_ms=now_ms)
            batch = rank_candidates(candidates, profile, queue,
                                    discovery_ratio=discover_ratio, limit=8)
        else:
            profile = compute_profile(events, now_ms=now_ms,
                                      current_hour_bucket=hour_bucket_at(now_ms))
            batch = rank_variant(candidates, events, queue, profile,
                                 discovery_ratio=discover_ratio, limit=8,
                                 blocked_tracks=frozenset(rejections[-16:]),
                                 **opts)

        for track in batch:
            obs = listen(track, round_rng, window_tracks, window_artists)
            m["served"] += 1
            phase_served[phase] += 1
            m["artists"][track["artist"]] += 1
            m["genres"][track["genre"]] += 1
            novel = track["id"] not in played_ever
            if novel:
                m["novel"] += 1
            if obs["skippedEarly"]:
                m["skips"] += 1
                phase_skips[phase] += 1
                m["streak"] += 1
                m["max_streak"] = max(m["max_streak"], m["streak"])
                rejections.append(track["id"])
            else:
                m["streak"] = 0
                if novel:
                    m["novel_ok"] += 1
                if obs["completionRatio"] >= 0.80:
                    m["completes"] += 1
                else:
                    m["partials"] += 1
            events.append({
                "trackId": track["id"], "artist": track["artist"],
                "genre": track["genre"], "startedAtMs": now_ms + round_i * 1000,
                "completionRatio": obs["completionRatio"],
                "playedMs": obs["playedMs"], "skippedEarly": obs["skippedEarly"],
                "repeated": False,
            })
            window_tracks[track["id"]] += 1
            window_artists[track["artist"]] += 1
            _decay_window(window_tracks, window_artists, events, len(events) - 1)
            queue.append(track)

    WORLD.affinity = base_affinity
    served = max(1, m["served"])
    counts = list(m["artists"].values())
    return {
        "ranker": ranker,
        "drift_at": drift_at,
        "skip_before_drift": round(phase_skips[0] / max(1, phase_served[0]), 4),
        "skip_after_drift": round(phase_skips[1] / max(1, phase_served[1]), 4),
        "discover_ratio": discover_ratio,
        "top_n_novelty": top_n_novelty,
        "served": m["served"],
        "early_skip_rate": round(m["skips"] / served, 4),
        "completion_rate": round(m["completes"] / served, 4),
        "partial_rate": round(m["partials"] / served, 4),
        "artist_diversity": round(len(counts) / served, 4),
        "max_artist_share": round(max(counts) / served, 4) if counts else 0.0,
        "novelty_rate": round(m["novel"] / served, 4),
        "novelty_acceptance": round(m["novel_ok"] / max(1, m["novel"]), 4),
        "max_consecutive_rejections": m["max_streak"],
        "history_events": n_events,
    }


# ---------------------------------------------------------------- sonda do perfil vazio / top-40

def probe(events, n_probes=300, seed=11):
    rng = random.Random(seed)
    now_ms = NOW_MS
    real = compute_profile(events, now_ms=now_ms)
    empty = compute_profile([], now_ms=now_ms)

    overlaps, identical = [], 0
    for _ in range(n_probes):
        cands = rng.sample(WORLD.tracks, 80)
        a = [t["id"] for t in rank_candidates(cands, real, [], discovery_ratio=0.45, limit=8)]
        b = [t["id"] for t in rank_candidates(cands, empty, [], discovery_ratio=0.45, limit=8)]
        if a == b:
            identical += 1
        if a:
            overlaps.append(len(set(a) & set(b)) / len(a))

    well_played = {e["trackId"] for e in events
                   if not e["skippedEarly"] and e["completionRatio"] >= 0.50}
    top40 = {t["trackId"] for t in real["topTracks"]}
    outside = well_played - top40
    return {
        "distinct_tracks_played_well": len(well_played),
        "top40_size": len(top40),
        "played_outside_top40": len(outside),
        "fraction_of_played_invisible_to_novelty_check":
            round(len(outside) / max(1, len(well_played)), 4),
        "lists_identical_to_real_profile_fraction": round(identical / n_probes, 4),
        "mean_overlap_at_8_with_real_profile":
            round(sum(overlaps) / len(overlaps), 4) if overlaps else 0.0,
        "artists_visible_to_familiarity": len(real["topArtists"]),
        "artist_share_visible": round(
            len(real["topArtists"]) / max(1, len({e["artist"] for e in events})), 4),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--days", type=int, default=90)
    ap.add_argument("--out", default="results.json")
    args = ap.parse_args()

    global WORLD
    WORLD = World(args.seed)
    results = {"seed": args.seed, "days": args.days, "runs": [], "probe": {}}

    configs = [
        ("current", 0.45, 40),
        ("empty_profile", 0.45, 40),
        ("novelty_full", 0.45, 40),
        ("session_only", 0.45, 40),
        ("rejects_only", 0.45, 40),
        ("bundle", 0.45, 40),
        ("bundle_no_session", 0.45, 40),
    ]
    for ranker, dr, topn in configs:
        for seed in (args.seed, args.seed + 1, args.seed + 2):
            results["runs"].append(
                simulate(args.days, seed, discover_ratio=dr, ranker=ranker,
                         top_n_novelty=topn))
            results["runs"][-1]["seed"] = seed
            results["runs"][-1]["phase"] = "estável"

    # Fase 2: a preferência muda no meio da sessão (MPB/rock → eletrônico/sertanejo).
    # Aqui explorar tem upside real: a variante que insiste no perfil antigo paga.
    drift_configs = [("current", 0.45, 40),
                     ("session_only", 0.45, 40),
                     ("novelty_full", 0.45, 40),
                     ("bundle_no_session", 0.45, 40),
                     ("bundle", 0.45, 40),
                     ("empty_profile", 0.45, 40)]
    for ranker, dr, topn in drift_configs:
        for seed in (args.seed, args.seed + 1, args.seed + 2):
            r = simulate(args.days, seed, discover_ratio=dr, ranker=ranker,
                         top_n_novelty=topn, drift_at=6)
            r["seed"] = seed
            r["phase"] = "deriva"
            results["runs"].append(r)

    wt, wa = Counter(), Counter()
    events, _ = make_listener(args.days, args.seed, wt, wa, NOW_MS)
    results["probe"] = probe(events)

    with open(args.out, "w") as f:
        json.dump(results, f, indent=2, ensure_ascii=False)
    print(json.dumps(results, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
