(() => {
  "use strict";

  // Exact DjVibe presets & smoothstep from base/automix/src/main/kotlin/app/myspoti/automix/DjSetPlanner.kt
  const VIBES = {
    CHILL:       { name: "Chill",       hint: "Easy pace",       sE: 0.24, tE: 0.24, sB: 88,  tB: 88  },
    WORKOUT:     { name: "Workout",     hint: "High energy",     sE: 0.86, tE: 0.86, sB: 132, tB: 132 },
    ASCEND:      { name: "Ascend",      hint: "Calm → vibrant",  sE: 0.22, tE: 0.90, sB: 88,  tB: 128 },
    DESCEND:     { name: "Descend",     hint: "Vibrant → calm",  sE: 0.90, tE: 0.22, sB: 128, tB: 88  },
    NIGHT_DRIVE: { name: "Night drive", hint: "Steady cruise",   sE: 0.48, tE: 0.48, sB: 108, tB: 108 },
    PARTY:       { name: "Party",       hint: "Keep it lively",  sE: 0.82, tE: 0.82, sB: 124, tB: 124 },
  };

  // Placeholder demo session items (clearly labeled as demo data)
  const DEMO_SETS = [
    [
      { title: "Amber Static",       artist: "Solis Room",        reason: "Fits the set’s energy", grad: "linear-gradient(135deg,#331637,#9b356e,#ff8a4c)" },
      { title: "Velvet Loop",        artist: "Maren & Co",        reason: "Related artist",        grad: "linear-gradient(135deg,#132234,#295d7a,#5eead4)" },
      { title: "Low Tide Echo",      artist: "Harbor Tape",       reason: "Smooth tempo step",     grad: "linear-gradient(135deg,#201430,#6b2b62,#ff7894)" },
      { title: "Neon Overpass",      artist: "Kairo Drift",       reason: "Fits the set’s energy", grad: "linear-gradient(135deg,#1b1f2a,#4a2c50,#e26d5c)" },
      { title: "Paper Satellites",   artist: "Juno Avenue",       reason: "Related artist",        grad: "linear-gradient(135deg,#11271e,#1f6f4f,#1ed760)" },
      { title: "Warm Signal",        artist: "Tessera",           reason: "Warm transition fit",   grad: "linear-gradient(135deg,#351d14,#96432b,#ff9f68)" },
      { title: "Afterglow FM",       artist: "Nocturne Unit",     reason: "Fits the set’s energy", grad: "linear-gradient(135deg,#1a1730,#543884,#ff7894)" },
      { title: "Glass Horizon",      artist: "Lin & Hale",        reason: "Set closer energy",     grad: "linear-gradient(135deg,#141d26,#2d4c63,#8ab4f8)" },
    ],
    [
      { title: "Streetlight Drift",  artist: "Bayside 09",        reason: "Fresh related pick",    grad: "linear-gradient(135deg,#2d1532,#82315f,#ff7894)" },
      { title: "Subtle Pulse",       artist: "Kina Sato",         reason: "Fits the set’s energy", grad: "linear-gradient(135deg,#10232b,#256377,#7dd3fc)" },
      { title: "Dusk Meridian",      artist: "Cobalt Wire",       reason: "Smooth tempo step",     grad: "linear-gradient(135deg,#23152c,#5e2a62,#c084fc)" },
      { title: "Warm Vinyl Air",     artist: "Toma",              reason: "Related artist",        grad: "linear-gradient(135deg,#331b12,#8c4220,#ffb067)" },
      { title: "Quiet Platform",     artist: "Rina & West",       reason: "Fits the set’s energy", grad: "linear-gradient(135deg,#162620,#2e6f56,#6ee7b7)" },
      { title: "Cassette Rain",      artist: "Loft Stereo",       reason: "Fresh related pick",    grad: "linear-gradient(135deg,#1c1c28,#494c78,#ff7894)" },
      { title: "Silver Corridor",    artist: "Nora V",            reason: "Steady arc match",      grad: "linear-gradient(135deg,#1f232c,#535b6e,#d1d5db)" },
      { title: "Last Tram Home",     artist: "Echo Arcade",       reason: "Set closer energy",     grad: "linear-gradient(135deg,#2c1620,#7a2e4d,#ff8a4c)" },
    ],
  ];

  const state = {
    view: "compare",
    djActive: true,
    sessionState: "playing", // playing | loading | empty
    vibe: "CHILL",
    setIdx: 0,
    currentVote: 0, // -1, 0, 1
    rowLikes: new Set(),
    currentTrack: {
      title: "Midnight Transit",
      artist: "Nadia K. · Demo",
      album: "Late Frequency",
    },
  };

  function smoothstep(start, end, t) {
    const c = Math.max(0, Math.min(1, t));
    const s = c * c * (3 - 2 * c);
    return start + (end - start) * s;
  }

  let toastTimer = 0;
  const toastEl = document.querySelector("[data-toast-el]");
  function toast(msg) {
    if (!toastEl) return;
    toastEl.textContent = msg;
    toastEl.hidden = false;
    window.clearTimeout(toastTimer);
    toastTimer = window.setTimeout(() => (toastEl.hidden = true), 1900);
  }

  // Refs
  const stage = document.querySelector("[data-stage]");
  const nowTitle = document.querySelector("[data-now-title]");
  const nowArtist = document.querySelector("[data-now-artist]");
  const nowAlbum = document.querySelector("[data-now-album]");
  const nowBpm = document.querySelector("[data-now-bpm]");
  const nowPlaytag = document.querySelector("[data-now-playtag]");
  const nowArt = document.querySelector("[data-now-art]");
  const nowLike = document.querySelector("[data-now-like]");
  const nowMix = document.querySelector("[data-now-mix]");
  const nowDislike = document.querySelector("[data-now-dislike]");
  const nowList = document.querySelector("[data-now-list]");
  const nowCount = document.querySelector("[data-now-count]");
  const nowVibeLabel = document.querySelector("[data-now-vibe-label]");
  const nowLoading = document.querySelector("[data-now-loading]");
  const nowEmpty = document.querySelector("[data-now-empty]");
  const nowDjBtn = document.querySelector("[data-now-dj-btn]");
  const nowDjLabel = document.querySelector("[data-now-dj-label]");
  const nowDjIcon = document.querySelector("[data-now-dj-icon]");
  const nowCaption = document.querySelector("[data-now-caption]");
  const nowDialog = document.querySelector("[data-now-dialog]");
  const nowRadios = document.querySelector("[data-now-radios]");

  const proStatus = document.querySelector("[data-pro-status]");
  const proTitle = document.querySelector("[data-pro-title]");
  const proArtist = document.querySelector("[data-pro-artist]");
  const proBpm = document.querySelector("[data-pro-bpm]");
  const proArt = document.querySelector("[data-pro-art]");
  const proLike = document.querySelector("[data-pro-like]");
  const proDislike = document.querySelector("[data-pro-dislike]");
  const proLikeLabel = document.querySelector("[data-pro-like-label]");
  const proDislikeLabel = document.querySelector("[data-pro-dislike-label]");
  const proVibeMeta = document.querySelector("[data-pro-vibe-meta]");
  const proChips = document.querySelector("[data-pro-chips]");
  const proArcLine = document.querySelector("[data-pro-arc-line]");
  const proArcArea = document.querySelector("[data-pro-arc-area]");
  const proArcDots = document.querySelector("[data-pro-arc-dots]");
  const proArcLabel = document.querySelector("[data-pro-arc-label]");
  const proLoading = document.querySelector("[data-pro-loading]");
  const proEmpty = document.querySelector("[data-pro-empty]");
  const proCount = document.querySelector("[data-pro-count]");
  const proList = document.querySelector("[data-pro-list]");
  const proMix = document.querySelector("[data-pro-mix]");
  const proDjBtn = document.querySelector("[data-pro-dj-btn]");
  const proDjLabel = document.querySelector("[data-pro-dj-label]");
  const proDjIcon = document.querySelector("[data-pro-dj-icon]");
  const voiceSheet = document.querySelector("[data-voice-sheet]");

  const eqIcon = `<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="3" y="10" width="3" height="10" rx="1.2"/><rect x="8.5" y="4" width="3" height="16" rx="1.2"/><rect x="14" y="8" width="3" height="12" rx="1.2"/><rect x="19.5" y="12" width="3" height="8" rx="1.2"/></svg>`;

  function render() {
    const v = VIBES[state.vibe];
    const isEmpty = state.sessionState === "empty";
    const isLoading = state.sessionState === "loading";
    const tracks = isEmpty ? [] : DEMO_SETS[state.setIdx];

    // Stage view
    stage?.setAttribute("data-stage", state.view);

    // Track cards
    if (isEmpty) {
      nowTitle.textContent = "Nothing playing yet";
      nowArtist.textContent = "Start a track and let Zeek find the flow";
      nowAlbum.textContent = "";
      nowBpm.textContent = "";
      nowPlaytag.textContent = "";
      proTitle.textContent = "Nothing playing yet";
      proArtist.textContent = "Start a Spotify track to begin";
      proBpm.textContent = "Waiting for playback";
    } else {
      nowTitle.textContent = state.currentTrack.title;
      nowArtist.textContent = state.currentTrack.artist;
      nowAlbum.textContent = state.currentTrack.album;
      nowBpm.textContent = "BPM unavailable for this stream";
      nowPlaytag.textContent = "PLAYING";
      proTitle.textContent = state.currentTrack.title;
      proArtist.textContent = state.currentTrack.artist;
      proBpm.textContent = "BPM unavailable · Spotify stream";
    }
    nowArt.innerHTML = eqIcon;
    proArt.innerHTML = eqIcon;

    // NOW controls (faithful: disabled when !djActive or empty; NO active vote highlight!)
    const canVoteNow = state.djActive && !isEmpty;
    nowLike.disabled = !canVoteNow;
    nowDislike.disabled = !canVoteNow;
    nowMix.disabled = !canVoteNow || isLoading;
    nowVibeLabel.textContent = `Vibe · ${v.name}`;
    nowLoading.hidden = !isLoading;
    nowEmpty.hidden = !isEmpty;
    nowDjBtn.classList.toggle("is-active", state.djActive);
    nowDjBtn.disabled = isLoading || (!state.djActive && isEmpty);
    nowDjLabel.textContent = state.djActive ? "Turn Off DJ Mode" : "Start DJ Mode";
    nowDjIcon.innerHTML = state.djActive
      ? `<rect x="6" y="6" width="12" height="12" rx="1.5"/>`
      : `<path d="M8 5v14l11-7z"/>`;
    nowCaption.textContent = state.djActive
      ? "Zeek is selecting the next songs in your queue."
      : "Like and dislike gently steer this session.";

    // NOW upcoming rows (faithful: plain index, art, title, artist)
    nowCount.textContent = `${tracks.length} songs`;
    nowList.innerHTML = tracks.length === 0
      ? `<p style="margin:6px 0;font-size:12.5px;color:var(--muted);">Upcoming songs will appear here.</p>`
      : tracks.map((t, i) => `
          <button class="now-row" type="button" data-skip-idx="${i}">
            <span class="now-row-num">${String(i + 1).padStart(2, "0")}</span>
            <span class="now-row-art" style="background:${t.grad}"></span>
            <span class="now-row-text">
              <strong>${t.title}</strong>
              <span>${t.artist}</span>
            </span>
          </button>`).join("");

    // NOW radio dialog
    nowRadios.innerHTML = Object.entries(VIBES).map(([key, item]) => `
      <button class="now-radio-row ${key === state.vibe ? "is-selected" : ""}" type="button" data-pick-vibe="${key}">
        <span class="radio-ring"></span>
        <span>${item.name}</span>
      </button>`).join("");

    // PROPOSED header & votes
    proStatus.classList.toggle("is-live", state.djActive && !isEmpty);
    proStatus.innerHTML = state.djActive && !isEmpty ? `<i></i> Live` : `<i></i> Standby`;
    proLike.classList.toggle("is-liked", state.currentVote === 1);
    proDislike.classList.toggle("is-disliked", state.currentVote === -1);
    proLikeLabel.textContent = state.currentVote === 1 ? "Liked" : "More like this";
    proDislikeLabel.textContent = state.currentVote === -1 ? "Disliked" : "Less like this";
    proLike.disabled = isEmpty;
    proDislike.disabled = isEmpty;

    // PROPOSED vibe chips
    proVibeMeta.textContent = v.sB === v.tB ? `${v.sB} BPM · ${v.hint}` : `${v.sB}→${v.tB} BPM · ${v.hint}`;
    proChips.innerHTML = Object.entries(VIBES).map(([key, item]) => `
      <button class="pro-chip ${key === state.vibe ? "is-active" : ""}" type="button" role="radio" aria-checked="${key === state.vibe}" data-pick-vibe="${key}">
        ${item.name}
      </button>`).join("");

    // PROPOSED energy arc SVG (exact smoothstep)
    const pts = Array.from({ length: 8 }, (_, i) => {
      const p = i / 7;
      const e = Math.max(0.08, Math.min(0.95, smoothstep(v.sE, v.tE, p) + state.currentVote * 0.05));
      return { x: 10 + p * 300, y: 39 - e * 31, e };
    });
    let d = `M ${pts[0].x.toFixed(1)} ${pts[0].y.toFixed(1)}`;
    for (let i = 0; i < pts.length - 1; i++) {
      const cx = (pts[i].x + pts[i + 1].x) / 2;
      d += ` C ${cx.toFixed(1)} ${pts[i].y.toFixed(1)}, ${cx.toFixed(1)} ${pts[i + 1].y.toFixed(1)}, ${pts[i + 1].x.toFixed(1)} ${pts[i + 1].y.toFixed(1)}`;
    }
    proArcLine.setAttribute("d", d);
    proArcArea.setAttribute("d", `${d} L 310 44 L 10 44 Z`);
    const svgNs = "http://www.w3.org/2000/svg";
    proArcDots.innerHTML = "";
    pts.forEach((pt, idx) => {
      const c = document.createElementNS(svgNs, "circle");
      c.setAttribute("cx", pt.x.toFixed(1));
      c.setAttribute("cy", pt.y.toFixed(1));
      c.setAttribute("r", idx === 0 ? "3.4" : "2.1");
      c.setAttribute("fill", idx === 0 ? "#FF8A4C" : "#FF7894");
      proArcDots.appendChild(c);
    });
    proArcLabel.textContent = state.currentVote > 0
      ? "Bias lifted · smoother high-energy match"
      : state.currentVote < 0
      ? "Bias softened · dialing back intensity"
      : "Smooth energy target across next 8 slots";

    // PROPOSED banners & queue rows
    proLoading.hidden = !isLoading;
    proEmpty.hidden = !isEmpty;
    proCount.textContent = `${tracks.length} tracks`;
    proList.innerHTML = tracks.map((t, i) => {
      const energyPct = Math.round(pts[i].e * 100);
      const liked = state.rowLikes.has(t.title);
      return `
        <div class="pro-row">
          <span class="pro-row-num">${String(i + 1).padStart(2, "0")}</span>
          <span class="pro-row-art" style="background:${t.grad}"></span>
          <div class="pro-row-info">
            <strong>${t.title}</strong>
            <small>${t.artist}</small>
            <span class="pro-reason">${t.reason}</span>
          </div>
          <div class="pro-row-right">
            <span class="energy-meter" title="Target energy ${energyPct}%"><span style="height:${energyPct}%"></span></span>
            <button class="row-mini-btn ${liked ? "is-liked" : ""}" type="button" data-row-like="${t.title}" aria-label="Like ${t.title}">
              <svg width="12" height="12" viewBox="0 0 24 24" fill="${liked ? "currentColor" : "none"}" stroke="currentColor" stroke-width="2.2"><path d="M7 10v11H4V10h3Zm4 11h6.8a2 2 0 0 0 1.96-1.6l1.1-5.5A2 2 0 0 0 18.9 11H15l.7-4.1A2 2 0 0 0 13.73 4.5L11 10v11Z"/></svg>
            </button>
            <button class="row-mini-btn" type="button" data-skip-idx="${i}" aria-label="Play ${t.title} now">
              <svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
            </button>
          </div>
        </div>`;
    }).join("");

    // PROPOSED pinned dock
    proMix.disabled = !state.djActive || isEmpty || isLoading;
    proDjBtn.disabled = isLoading || (!state.djActive && isEmpty);
    proDjBtn.classList.toggle("is-active", state.djActive);
    proDjLabel.textContent = state.djActive ? "Stop DJ" : "Start DJ Mode";
    proDjIcon.innerHTML = state.djActive
      ? `<rect x="6" y="6" width="12" height="12" rx="1.8"/>`
      : `<path d="M8 5v14l11-7z"/>`;

    // Bind dynamic row & vibe buttons
    document.querySelectorAll("[data-pick-vibe]").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.vibe = btn.getAttribute("data-pick-vibe");
        nowDialog.hidden = true;
        render();
        toast(`Vibe set to ${VIBES[state.vibe].name}`);
      });
    });

    document.querySelectorAll("[data-skip-idx]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const idx = Number(btn.getAttribute("data-skip-idx"));
        const picked = DEMO_SETS[state.setIdx][idx];
        if (!picked) return;
        state.currentTrack = { title: picked.title, artist: picked.artist, album: "Demo queue" };
        state.currentVote = 0;
        render();
        toast(`Playing demo track: ${picked.title}`);
      });
    });

    document.querySelectorAll("[data-row-like]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const t = btn.getAttribute("data-row-like");
        if (state.rowLikes.has(t)) state.rowLikes.delete(t);
        else state.rowLikes.add(t);
        render();
        toast(state.rowLikes.has(t) ? `Saved local like: ${t}` : `Removed local like: ${t}`);
      });
    });
  }

  // Global view & control listeners
  document.querySelectorAll("[data-view]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.view = btn.getAttribute("data-view");
      document.querySelectorAll("[data-view]").forEach((b) => {
        const active = b === btn;
        b.classList.toggle("is-active", active);
        b.setAttribute("aria-selected", String(active));
      });
      render();
    });
  });

  function setDj(on) {
    state.djActive = on;
    document.querySelectorAll("[data-dj-toggle]").forEach((b) => {
      b.classList.toggle("is-active", (b.getAttribute("data-dj-toggle") === "on") === on);
    });
    render();
  }

  document.querySelectorAll("[data-dj-toggle]").forEach((btn) => {
    btn.addEventListener("click", () => setDj(btn.getAttribute("data-dj-toggle") === "on"));
  });

  document.querySelectorAll("[data-state-toggle]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.sessionState = btn.getAttribute("data-state-toggle");
      document.querySelectorAll("[data-state-toggle]").forEach((b) => b.classList.toggle("is-active", b === btn));
      render();
    });
  });

  document.querySelector("[data-annotations-toggle]")?.addEventListener("change", (e) => {
    document.body.classList.toggle("hide-pins", !e.target.checked);
  });

  // In-phone buttons
  nowDjBtn?.addEventListener("click", () => { setDj(!state.djActive); toast(state.djActive ? "DJ Mode started" : "DJ Mode turned off"); });
  proDjBtn?.addEventListener("click", () => { setDj(!state.djActive); toast(state.djActive ? "DJ Mode started" : "DJ Mode turned off"); });

  nowLike?.addEventListener("click", () => { state.currentVote = 1; render(); toast("Liked (Notice: current UI shows no active highlight)"); });
  nowDislike?.addEventListener("click", () => { state.currentVote = -1; render(); toast("Disliked (Notice: current UI shows no active highlight)"); });
  proLike?.addEventListener("click", () => { state.currentVote = state.currentVote === 1 ? 0 : 1; render(); toast(state.currentVote === 1 ? "Steering toward more like this" : "Feedback cleared"); });
  proDislike?.addEventListener("click", () => { state.currentVote = state.currentVote === -1 ? 0 : -1; render(); toast(state.currentVote === -1 ? "Steering away from this track" : "Feedback cleared"); });

  function mixSet() {
    state.setIdx = (state.setIdx + 1) % DEMO_SETS.length;
    render();
    toast("Mixed up demo queue with fresh picks");
  }
  nowMix?.addEventListener("click", mixSet);
  proMix?.addEventListener("click", mixSet);

  document.querySelector("[data-open-now-dialog]")?.addEventListener("click", () => (nowDialog.hidden = false));
  document.querySelector("[data-close-now-dialog]")?.addEventListener("click", () => (nowDialog.hidden = true));

  document.querySelector("[data-open-voice]")?.addEventListener("click", () => (voiceSheet.hidden = false));
  document.querySelector("[data-close-voice]")?.addEventListener("click", () => (voiceSheet.hidden = true));
  document.querySelectorAll("[data-voice-opt]").forEach((opt) => {
    opt.addEventListener("click", () => {
      document.querySelectorAll("[data-voice-opt]").forEach((o) => {
        const active = o === opt;
        o.classList.toggle("is-active", active);
        o.querySelector(".voice-check").textContent = active ? "●" : "○";
      });
    });
  });
  document.querySelector("[data-pace-slider]")?.addEventListener("input", (e) => {
    document.querySelector("[data-pace-val]").textContent = `${Number(e.target.value).toFixed(2)}×`;
  });

  document.querySelectorAll("[data-toast]").forEach((btn) => {
    btn.addEventListener("click", () => toast(btn.getAttribute("data-toast")));
  });

  render();
})();
