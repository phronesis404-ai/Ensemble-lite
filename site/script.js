(() => {
  "use strict";

  document.documentElement.classList.add("js-ready");

  // Sticky header border state
  const header = document.querySelector("[data-header]");
  if (header) {
    const syncHeader = () => header.classList.toggle("is-scrolled", window.scrollY > 12);
    syncHeader();
    window.addEventListener("scroll", syncHeader, { passive: true });
  }

  // Mobile navigation drawer
  const menuToggle = document.querySelector("[data-menu-toggle]");
  const mobileNav = document.querySelector("[data-mobile-nav]");
  if (menuToggle && mobileNav) {
    const closeMenu = () => {
      menuToggle.setAttribute("aria-expanded", "false");
      mobileNav.hidden = true;
    };
    menuToggle.addEventListener("click", () => {
      const open = menuToggle.getAttribute("aria-expanded") !== "true";
      menuToggle.setAttribute("aria-expanded", String(open));
      mobileNav.hidden = !open;
    });
    mobileNav.querySelectorAll("a").forEach((link) => link.addEventListener("click", closeMenu));
  }

  // Scroll reveal
  const reveals = document.querySelectorAll(".reveal");
  if ("IntersectionObserver" in window && !window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    const io = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            entry.target.classList.add("is-visible");
            io.unobserve(entry.target);
          }
        }
      },
      { threshold: 0.12, rootMargin: "0px 0px -30px 0px" }
    );
    reveals.forEach((el) => io.observe(el));
  } else {
    reveals.forEach((el) => el.classList.add("is-visible"));
  }

  // Hero Immersive / Classic screenshot switcher
  const heroLookButtons = document.querySelectorAll("[data-hero-look]");
  const heroHome = document.querySelector("[data-hero-home]");
  const heroPlayer = document.querySelector("[data-hero-player]");
  const heroStage = document.querySelector(".hero-stage");
  const phones = document.querySelectorAll(".phone");
  const lookAssets = {
    immersive: {
      home: "assets/screenshots/immersive-home.jpg",
      player: "assets/screenshots/immersive-player.jpg",
      homeAlt: "Ensemble Immersive home screen showing library shortcuts, playlists, and floating player bar",
      playerAlt: "Ensemble Immersive now playing screen with album artwork, playback controls, lyrics, and queue shortcuts",
    },
    classic: {
      home: "assets/screenshots/home.jpg",
      player: "assets/screenshots/player.jpg",
      homeAlt: "Ensemble Classic home screen with filter chips, quick shortcuts, and Daily Mixes",
      playerAlt: "Ensemble Classic now playing screen with shuffle, repeat, device picker, and lyrics sheet",
    },
  };

  heroLookButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      const look = btn.getAttribute("data-hero-look");
      const target = lookAssets[look];
      if (!target || !heroHome || !heroPlayer) return;

      heroLookButtons.forEach((b) => {
        const active = b === btn;
        b.classList.toggle("is-active", active);
        b.setAttribute("aria-selected", String(active));
      });
      heroStage?.classList.toggle("is-classic", look === "classic");

      phones.forEach((p) => p.classList.add("is-swapping"));
      window.setTimeout(() => {
        heroHome.src = target.home;
        heroHome.alt = target.homeAlt;
        heroPlayer.src = target.player;
        heroPlayer.alt = target.playerAlt;
        phones.forEach((p) => p.classList.remove("is-swapping"));
      }, 160);
    });
  });

  // Zeek DJ interactive vibe curve (exact values and smoothstep from base/automix/.../DjSetPlanner.kt)
  const VIBES = {
    CHILL:       { label: "Chill",       startEnergy: 0.24, targetEnergy: 0.24, startBpm: 88,  targetBpm: 88  },
    WORKOUT:     { label: "Workout",     startEnergy: 0.86, targetEnergy: 0.86, startBpm: 132, targetBpm: 132 },
    ASCEND:      { label: "Ascend",      startEnergy: 0.22, targetEnergy: 0.90, startBpm: 88,  targetBpm: 128 },
    DESCEND:     { label: "Descend",     startEnergy: 0.90, targetEnergy: 0.22, startBpm: 128, targetBpm: 88  },
    NIGHT_DRIVE: { label: "Night drive", startEnergy: 0.48, targetEnergy: 0.48, startBpm: 108, targetBpm: 108 },
    PARTY:       { label: "Party",       startEnergy: 0.82, targetEnergy: 0.82, startBpm: 124, targetBpm: 124 },
  };

  function smoothstep(start, end, t) {
    const c = Math.max(0, Math.min(1, t));
    const s = c * c * (3 - 2 * c);
    return start + (end - start) * s;
  }

  let currentVibe = "CHILL";
  let feedbackBias = 0; // -1, 0, +1 (local UI preview only)
  let highlightOffset = 0;

  const vibeButtons = document.querySelectorAll("[data-vibe]");
  const vibeRange = document.querySelector("[data-vibe-range]");
  const curveLine = document.querySelector("[data-curve-line]");
  const curveArea = document.querySelector("[data-curve-area]");
  const curvePoints = document.querySelector("[data-curve-points]");
  const slotStrip = document.querySelector("[data-slot-strip]");
  const feedbackStatus = document.querySelector("[data-feedback-status]");
  const feedbackButtons = document.querySelectorAll("[data-feedback]");
  const mixBtn = document.querySelector("[data-mix-btn]");

  function renderCurve() {
    const v = VIBES[currentVibe];
    if (!v || !curveLine || !curveArea || !curvePoints || !slotStrip) return;

    const slots = Array.from({ length: 8 }, (_, idx) => {
      const progress = idx / 7;
      const baseEnergy = smoothstep(v.startEnergy, v.targetEnergy, progress);
      const energy = Math.max(0.08, Math.min(0.96, baseEnergy + feedbackBias * 0.06));
      const bpm = Math.round(smoothstep(v.startBpm, v.targetBpm, progress) + feedbackBias * 3);
      return { num: idx + 1, energy, bpm };
    });

    const x0 = 28;
    const x1 = 392;
    const yTop = 18;
    const yBottom = 108;
    const coords = slots.map((s, i) => ({
      x: x0 + (i / 7) * (x1 - x0),
      y: yBottom - s.energy * (yBottom - yTop),
      ...s,
    }));

    // Build smooth cubic curve through points
    let lineD = `M ${coords[0].x.toFixed(1)} ${coords[0].y.toFixed(1)}`;
    for (let i = 0; i < coords.length - 1; i++) {
      const p0 = coords[i];
      const p1 = coords[i + 1];
      const cx = (p0.x + p1.x) / 2;
      lineD += ` C ${cx.toFixed(1)} ${p0.y.toFixed(1)}, ${cx.toFixed(1)} ${p1.y.toFixed(1)}, ${p1.x.toFixed(1)} ${p1.y.toFixed(1)}`;
    }
    const areaD = `${lineD} L ${coords[coords.length - 1].x.toFixed(1)} ${yBottom + 6} L ${coords[0].x.toFixed(1)} ${yBottom + 6} Z`;
    curveLine.setAttribute("d", lineD);
    curveArea.setAttribute("d", areaD);

    // Points
    const svgNs = "http://www.w3.org/2000/svg";
    curvePoints.innerHTML = "";
    coords.forEach((pt, idx) => {
      const isHi = idx === highlightOffset % 8 || idx === (highlightOffset + 3) % 8;
      const circle = document.createElementNS(svgNs, "circle");
      circle.setAttribute("cx", pt.x.toFixed(1));
      circle.setAttribute("cy", pt.y.toFixed(1));
      circle.setAttribute("r", isHi ? "5.2" : "3.6");
      circle.setAttribute("fill", isHi ? "#FF8A4C" : "#FF7894");
      circle.setAttribute("stroke", "#0D0F14");
      circle.setAttribute("stroke-width", "1.6");
      curvePoints.appendChild(circle);
    });

    // Slot pills
    slotStrip.innerHTML = "";
    slots.forEach((s, idx) => {
      const isHi = idx === highlightOffset % 8 || idx === (highlightOffset + 3) % 8;
      const cell = document.createElement("div");
      cell.className = "slot-cell" + (isHi ? " is-highlighted" : "");
      cell.innerHTML = `<span class="slot-num">${String(s.num).padStart(2, "0")}</span><span class="slot-bpm">${s.bpm} BPM</span>`;
      slotStrip.appendChild(cell);
    });

    if (vibeRange) {
      const firstBpm = slots[0].bpm;
      const lastBpm = slots[7].bpm;
      const firstE = Math.round(slots[0].energy * 100);
      const lastE = Math.round(slots[7].energy * 100);
      vibeRange.textContent =
        firstBpm === lastBpm
          ? `${firstBpm} BPM · ${firstE}% energy`
          : `${firstBpm}→${lastBpm} BPM · ${firstE}%→${lastE}%`;
    }

    if (feedbackStatus) {
      feedbackStatus.textContent =
        feedbackBias > 0 ? "Bias: lifted (+like)" : feedbackBias < 0 ? "Bias: dialed back (−dislike)" : "Bias: neutral";
    }
  }

  vibeButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      currentVibe = btn.getAttribute("data-vibe") || "CHILL";
      vibeButtons.forEach((b) => {
        const active = b === btn;
        b.classList.toggle("is-active", active);
        b.setAttribute("aria-checked", String(active));
      });
      renderCurve();
    });
  });

  feedbackButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      const kind = btn.getAttribute("data-feedback");
      const next = kind === "like" ? 1 : -1;
      feedbackBias = feedbackBias === next ? 0 : next;
      feedbackButtons.forEach((b) => {
        const isCurrent = (b.getAttribute("data-feedback") === "like" && feedbackBias === 1) ||
                          (b.getAttribute("data-feedback") === "dislike" && feedbackBias === -1);
        b.classList.toggle("is-active", isCurrent);
      });
      renderCurve();
    });
  });

  mixBtn?.addEventListener("click", () => {
    highlightOffset = (highlightOffset + 2) % 8;
    renderCurve();
  });

  renderCurve();

  // Gallery look filters
  const filterButtons = document.querySelectorAll("[data-look-filter]");
  const shotCards = document.querySelectorAll("[data-gallery] .shot-card");
  filterButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      const filter = btn.getAttribute("data-look-filter");
      filterButtons.forEach((b) => {
        const active = b === btn;
        b.classList.toggle("is-active", active);
        b.setAttribute("aria-selected", String(active));
      });
      shotCards.forEach((card) => {
        const show = filter === "all" || card.getAttribute("data-category") === filter;
        card.hidden = !show;
      });
    });
  });

  // Lightbox
  const lightbox = document.querySelector("[data-lightbox]");
  const lightboxImg = document.querySelector("[data-lightbox-img]");
  const lightboxCap = document.querySelector("[data-lightbox-caption]");
  let lastFocused = null;

  function closeLightbox() {
    if (!lightbox) return;
    lightbox.hidden = true;
    document.body.style.overflow = "";
    lastFocused?.focus();
  }

  document.querySelectorAll("[data-lightbox-src]").forEach((trigger) => {
    trigger.addEventListener("click", () => {
      if (!lightbox || !lightboxImg || !lightboxCap) return;
      lastFocused = trigger;
      lightboxImg.src = trigger.getAttribute("data-lightbox-src") || "";
      lightboxImg.alt = trigger.querySelector("img")?.alt || "App screenshot";
      lightboxCap.textContent = trigger.getAttribute("data-lightbox-caption") || "";
      lightbox.hidden = false;
      document.body.style.overflow = "hidden";
      lightbox.querySelector(".lightbox-close")?.focus();
    });
  });

  document.querySelectorAll("[data-lightbox-close]").forEach((el) => el.addEventListener("click", closeLightbox));
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && lightbox && !lightbox.hidden) closeLightbox();
  });

  // Copy build commands
  document.querySelectorAll("[data-copy-target]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const id = btn.getAttribute("data-copy-target");
      const target = id ? document.getElementById(id) : null;
      if (!target) return;
      const text = target.textContent || "";
      try {
        await navigator.clipboard.writeText(text);
        btn.textContent = "Copied";
        btn.classList.add("is-copied");
        window.setTimeout(() => {
          btn.textContent = "Copy";
          btn.classList.remove("is-copied");
        }, 1800);
      } catch {
        btn.textContent = "Select text";
        window.setTimeout(() => (btn.textContent = "Copy"), 1800);
      }
    });
  });

  // Gradle module explorer
  const MODULES = {
    app: "Jetpack Compose UI (Classic & Immersive looks), Zeek DJ screens/replenisher, Android TV interface, and app wiring.",
    automix: "Pure Kotlin song analysis, DjSetPlanner & DjVibe mood curves, Camelot harmonic scoring, and Beat This! cue planning.",
    "api-spotify": "Spotify Web Player API implementation, GraphQL operations, library/playlist mappers, Jam, and listen sync.",
    "host-android": "Hidden WebView host driving the official Spotify Web Player, media session, notification, and Android Auto browsing.",
    "engine-android": "Native Android audio engine with checked-in ARM Rust transport libraries (liborpheon_audio.so).",
    extensions: "Rhino-based sandbox for third-party scripts (manifest, permissions, source pipelines, and catalogues).",
    "api-ytmusic": "YouTube Music account provider integration for listen sync, library read, and recommendation shelves.",
    catalog: "Multi-provider metadata search (albums, artists, ISRC) in user-defined order with signed script updates.",
    wear: "Companion Wear OS module linking with the phone app for session and playlist access.",
    pass: "Local-network QR transfer helper to pass app setup between your own devices.",
  };

  const moduleButtons = document.querySelectorAll("[data-module]");
  const moduleDetail = document.querySelector("[data-module-detail]");
  moduleButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      const key = btn.getAttribute("data-module");
      if (!key || !MODULES[key] || !moduleDetail) return;
      moduleButtons.forEach((b) => {
        const active = b === btn;
        b.classList.toggle("is-active", active);
        b.setAttribute("aria-selected", String(active));
      });
      moduleDetail.innerHTML = `<strong>:${key}</strong> — ${MODULES[key]}`;
    });
  });
})();
