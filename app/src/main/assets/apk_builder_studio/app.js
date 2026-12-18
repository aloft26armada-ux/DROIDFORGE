/* Hybrid Android APK Builder Studio — Complete Frontend Controller */
const COMPONENTS_19 = [
  "Text", "Button", "Image", "TextInput", "PasswordField", "Card", "Container",
  "Row", "Column", "List", "Toolbar", "NavigationBar", "Tabs", "Dialog",
  "Switch", "Checkbox", "RadioButton", "ProgressIndicator", "WebView"
];

const State = {
  view: "dashboard",
  projects: [],
  activeProjectId: "",
  templates: [],
  visualSchema: { version: 1, screens: [] },
  activeScreenIdx: 0,
  selectedCompIdx: -1,
  undoStack: [],
  redoStack: [],
  ideFiles: [],
  ideExpandedDirs: new Set(),
  sidebarOpen: false,
  ideDrawerOpen: false,
  ideTreeFilter: "",
  ideFontSize: Number(localStorage.getItem("apkbuilder_ide_font_size") || 13),
  ideBaseFontSize: 13,
  ideMinFontSize: 7,
  ideMaxFontSize: 34,
  activeFilePath: "",
  autosaveTimer: null,
  sseSource: null,
  activeBuildJobId: "",
  activePrepRows: {},
  prepCollapsed: true,
  prepUserPinned: false,
  historyCollapsed: true,
  buildHistoryItems: [],
  logWrap: true,
  logExpanded: false,
  latestWhatWentWrong: "",
  expandedProjectConfigIds: new Set(),
  artifactsByBuildJobId: {},
  expandedHistoryDetailIds: new Set(),
  projectsTab: "list",
  ghTab: "config",
  ghConfig: null,
  ghRepos: [],
  ghRepoDetails: null,
  ghBranches: [],
  ghLatestCommit: null,
  ghCommits: [],
  ghDetected: null,
  ghBranchSyncTimer: null,
  ghProjectFiles: [],
  ghStagedPaths: new Set(),
  ghStageAllActive: false,
  ghStagedPreviewOpen: false,
  ghActivePushJobId: "",
  ghPushPollTimer: null,
  resources: [],
  downloads: [],
  cacheStats: {}
};

async function api(method, path, body) {
  const opts = { method, headers: { "Content-Type": "application/json" } };
  if (body !== undefined && method !== "GET") opts.body = JSON.stringify(body);
  const res = await fetch(path, opts);
  const data = await res.json().catch(() => ({ ok: false, error: "Invalid JSON response" }));
  if (!res.ok && data.ok === undefined) data.ok = false;
  return data;
}

function fmtBytes(b) {
  const n = Number(b || 0);
  if (n < 1024) return n + " B";
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + " KB";
  if (n < 1024 * 1024 * 1024) return (n / (1024 * 1024)).toFixed(1) + " MB";
  return (n / (1024 * 1024 * 1024)).toFixed(2) + " GB";
}

function fmtTime(ms) {
  if (!ms) return "—";
  return new Date(ms).toLocaleString();
}

function esc(s) {
  return String(s == null ? "" : s)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

function toast(msg) {
  const t = document.getElementById("toast");
  t.textContent = msg;
  t.classList.add("show");
  clearTimeout(toast._tm);
  toast._tm = setTimeout(() => t.classList.remove("show"), 3200);
}

async function copyTextToClipboard(text, label, buttonEl) {
  const payload = String(text || "");
  if (!payload.trim()) {
    toast("Nothing to copy yet");
    return false;
  }
  let ok = false;
  try {
    if (window.AndroidApkBuilder && typeof window.AndroidApkBuilder.copyToClipboard === "function") {
      ok = !!window.AndroidApkBuilder.copyToClipboard(payload);
    }
  } catch (e) {
    ok = false;
  }
  if (!ok && navigator.clipboard && navigator.clipboard.writeText) {
    try {
      await navigator.clipboard.writeText(payload);
      ok = true;
    } catch (e) {
      ok = false;
    }
  }
  if (!ok) {
    try {
      const ta = document.createElement("textarea");
      ta.value = payload;
      ta.setAttribute("readonly", "");
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      ta.style.top = "0";
      ta.style.left = "0";
      document.body.appendChild(ta);
      ta.focus();
      ta.select();
      ok = document.execCommand("copy");
      document.body.removeChild(ta);
    } catch (e) {
      ok = false;
    }
  }
  if (ok) {
    toast("Copied " + (label || "text") + " (" + payload.length.toLocaleString() + " chars)");
    if (buttonEl) {
      const orig = buttonEl.dataset.origLabel || buttonEl.textContent;
      buttonEl.dataset.origLabel = orig;
      buttonEl.textContent = "✓ Copied!";
      clearTimeout(buttonEl._copyTimer);
      buttonEl._copyTimer = setTimeout(() => { buttonEl.textContent = orig; }, 1800);
    }
  } else {
    toast("Copy failed — select text directly in the log box");
  }
  return ok;
}

const UI = {
  switchView(view) {
    State.view = view;
    document.querySelectorAll(".view").forEach(v => v.classList.remove("active"));
    const el = document.getElementById("view-" + view);
    if (el) el.classList.add("active");
    const mainContent = document.getElementById("mainContent");
    if (mainContent) mainContent.classList.toggle("editor-fullscreen", view === "editor");
    document.body.classList.toggle("on-build-view", view === "build");
    document.querySelectorAll("[data-view]").forEach(b => b.classList.toggle("active", b.dataset.view === view));
    setSidebarOpen(false);
    setIdeFilesDrawerOpen(false);

    const titles = {
      dashboard: "Dashboard", projects: "Projects", visual: "Visual App Builder",
      editor: "Code Editor", build: "Build Center", resources: "Resource Manager",
      exports: "Keystores and Signing", templates: "Templates", ai: "AI Assistant", settings: "Settings"
    };
    document.getElementById("pageTitle").textContent = titles[view] || "Studio";

    if (view === "dashboard") loadDashboard();
    if (view === "projects") {
      loadProjects();
      if (State.projectsTab === "github") {
        loadUnifiedGithubWorkspace(false);
      } else {
        refreshGithubStatusBadgeQuietly();
      }
    }
    if (view === "visual") loadVisualBuilder();
    if (view === "editor") loadFileExplorer();
    if (view === "build") loadBuildCenter();
    if (view === "resources") loadResourceManager();
    if (view === "exports") loadKeystoresAndSigning();
    if (view === "templates") loadTemplates();
    if (view === "settings") {
      loadSettings();
    }
  },
  switchProjectsTab(tab) {
    State.projectsTab = tab === "github" ? "github" : "list";
    const isGh = State.projectsTab === "github";
    const tList = document.getElementById("projectsTabList");
    const tGh = document.getElementById("projectsTabGithub");
    const pList = document.getElementById("projectsPanelList");
    const pGh = document.getElementById("projectsPanelGithub");
    if (tList) { tList.classList.toggle("active", !isGh); tList.setAttribute("aria-selected", String(!isGh)); }
    if (tGh) { tGh.classList.toggle("active", isGh); tGh.setAttribute("aria-selected", String(isGh)); }
    if (pList) pList.style.display = isGh ? "none" : "block";
    if (pGh) pGh.style.display = isGh ? "block" : "none";
    if (!isGh) loadProjects();
    if (isGh) {
      UI.switchGithubTab(State.ghTab || "config", false);
      loadUnifiedGithubWorkspace(false);
    }
  },
  switchGithubTab(tab, refreshIfNeeded = true) {
    const valid = ["config", "repos", "push", "history"];
    State.ghTab = valid.includes(tab) ? tab : "config";
    const map = {
      config: ["ghTabConfig", "ghSecConfig"],
      repos: ["ghTabRepos", "ghSecRepos"],
      push: ["ghTabPush", "ghSecPush"],
      history: ["ghTabHistory", "ghSecHistory"]
    };
    for (const [key, [btnId, panelId]] of Object.entries(map)) {
      const active = key === State.ghTab;
      const btn = document.getElementById(btnId);
      const panel = document.getElementById(panelId);
      if (btn) {
        btn.classList.toggle("active", active);
        btn.setAttribute("aria-selected", String(active));
      }
      if (panel) {
        panel.style.display = active ? "block" : "none";
        panel.classList.toggle("active", active);
      }
    }
    if (refreshIfNeeded) {
      if (State.ghTab === "push") {
        if (!State.ghProjectFiles.length) loadGithubProjectFiles();
        else updateGhStagedSummary();
      } else if (State.ghTab === "repos") {
        renderGithubRepoSelect();
        renderGithubRepoSummaryFromState();
      } else if (State.ghTab === "history") {
        renderGithubCommitsFromState();
      }
    }
  },
  openCreateProjectModal() {
    if (State.view === "projects" && State.projectsTab !== "list") {
      UI.switchProjectsTab("list");
    }
    document.getElementById("createProjectModal").style.display = "grid";
  },
  closeModal(id) {
    document.getElementById(id).style.display = "none";
  }
};

function getActiveProject() {
  return State.projects.find(p => p.id === State.activeProjectId) || null;
}

function updateGlobalResourceBar(stats, missingCount) {
  if (!stats) return;
  State.cacheStats = stats;
  const st = stats.system_status || "READY";
  document.getElementById("rsSystemStatus").textContent = st;
  const dot = document.getElementById("rsStatusDot");
  dot.className = "dot " + (st === "READY" ? "dot-green" : (st === "DOWNLOADING" ? "dot-amber" : "dot-red"));
  document.getElementById("rsCachedCount").textContent = stats.total_cached_resources || 0;
  document.getElementById("rsCacheSize").textContent = fmtBytes(stats.total_cache_bytes || 0);
  document.getElementById("rsDiskFree").textContent = fmtBytes(stats.available_disk_bytes || 0);
  if (missingCount !== undefined) document.getElementById("rsMissingCount").textContent = missingCount;
  const dl = stats.downloads_in_progress || 0;
  document.getElementById("rsDownloadActivity").textContent = dl > 0 ? (dl + " active") : "Idle";
  document.getElementById("rsHitRate").textContent = (stats.hit_rate_percent || 0) + "%";
}

function disconnectSse() {
  if (State.sseSource) {
    try { State.sseSource.close(); } catch (e) {}
    State.sseSource = null;
  }
}

function connectSse() {
  disconnectSse();
  try {
    const es = new EventSource("/api/events");
    State.sseSource = es;
    es.addEventListener("connected", (e) => {
      document.getElementById("sseBadge").textContent = "SSE Live";
      const d = JSON.parse(e.data);
      if (d.cache) updateGlobalResourceBar(d.cache);
      if (d.active_builds && d.active_builds.length) {
        applyActiveBackgroundBuilds(d.active_builds, false);
      } else {
        syncActiveBackgroundBuild(false);
      }
    });
    es.addEventListener("build_state", (e) => {
      const d = JSON.parse(e.data);
      if (!State.activeBuildJobId || d.build_job_id === State.activeBuildJobId) {
        State.activeBuildJobId = d.build_job_id;
        renderBuildStateBanner(d.state, d.label, d.detail, d.progress);
      }
      const isTerminal = d.state === "SUCCESS" || d.state === "FAILED" || d.state === "CANCELLED";
      if (!isTerminal) {
        renderBgBuildTopBanner({
          build_job_id: d.build_job_id,
          project_name: (getActiveProject() && getActiveProject().name) || "Android Project",
          label: d.label || d.state,
          detail: d.detail || "",
          progress: d.progress || 0
        });
      } else {
        renderBgBuildTopBanner(null);
      }
      refreshCacheStatusQuietly();
      if (isTerminal) {
        loadBuildHistory();
        if (d.build_job_id && (!State.activeBuildJobId || d.build_job_id === State.activeBuildJobId)) {
          viewBuildLogs(d.build_job_id, false);
        }
        if (d.state === "SUCCESS") {
          toast("Build succeeded! APK/AAB is ready in Build Center History.");
        }
      }
    });
    es.addEventListener("resource_prep", (e) => {
      const d = JSON.parse(e.data);
      const key = d.resource_type + ":" + d.version;
      State.activePrepRows[key] = d;
      renderLivePrepRows();
      refreshCacheStatusQuietly();
    });
    es.addEventListener("build_log", (e) => {
      const d = JSON.parse(e.data);
      if (!State.activeBuildJobId || d.build_job_id === State.activeBuildJobId) {
        appendBuildLogLine(`[${d.level}] ${d.line}`);
      }
    });
    es.addEventListener("github_push", (e) => {
      const d = JSON.parse(e.data);
      if (State.ghActivePushJobId && d.push_job_id === State.ghActivePushJobId) {
        renderGhPushProgress(d.phase, d.progress, d.message, d.files_done, d.files_total);
      }
    });
    es.onerror = () => {
      document.getElementById("sseBadge").textContent = "Reconnecting...";
    };
  } catch (err) {
    console.error(err);
  }
}

async function refreshCacheStatusQuietly() {
  const r = await api("GET", "/api/resources/status");
  if (r.ok && r.stats) updateGlobalResourceBar(r.stats);
}

// ============================================================================
// 1. DASHBOARD & PROJECTS
// ============================================================================
async function loadDashboard() {
  const [health, builds] = await Promise.all([api("GET", "/api/health"), api("GET", "/api/builds")]);
  if (health.ok) {
    updateGlobalResourceBar(health.cache);
    document.getElementById("dashProjectsCount").textContent = health.projects_count || 0;
    document.getElementById("dashCacheCount").textContent = health.cache.total_cached_resources || 0;
    document.getElementById("dashCacheSub").textContent = fmtBytes(health.cache.total_cache_bytes) + " persisted globally";
    document.getElementById("dashHitRate").textContent = (health.cache.hit_rate_percent || 0) + "%";
    document.getElementById("dashHitSub").textContent = `${health.cache.total_hits || 0} hits · ${health.cache.total_misses || 0} misses`;
    document.getElementById("dashArtifactsCount").textContent = health.artifacts_count || 0;
  }
  const el = document.getElementById("dashRecentBuilds");
  const list = (builds.builds || []).slice(0, 6);
  el.innerHTML = list.length ? list.map(b => `
    <div class="list-row">
      <div>
        <strong>${esc(b.build_type.toUpperCase())} ${esc(b.output_format.toUpperCase())}</strong>
        <div class="muted">${esc(b.id)} · Hits ${b.cache_hit_count} / Misses ${b.cache_miss_count}</div>
      </div>
      <span class="pill ${statusPillClass(b.status)}">${esc(b.status)}</span>
    </div>`).join("") : `<div class="muted">No builds yet. Create or select a project and click Build APK.</div>`;
}

function renderProjectsList() {
  const grid = document.getElementById("projectsGrid");
  if (!grid) return;
  if (!State.projects.length) {
    grid.innerHTML = `<p class="muted">No Android projects yet. Create one, import a ZIP/Git repository, or pick a template.</p>`;
    return;
  }

  grid.innerHTML = State.projects.map(p => {
    const cfg = p.configuration || {};
    const active = p.id === State.activeProjectId;
    const cfgExpanded = State.expandedProjectConfigIds.has(p.id);
    return `
      <div class="project-item ${active ? "active-project" : ""}" data-project-card="${esc(p.id)}">
        <div class="project-item-head">
          <div class="project-item-title-wrap">
            <div class="project-item-title-row">
              <strong>${esc(p.name)}</strong>
              ${active ? `<span class="pill pill-green">ACTIVE</span>` : ""}
            </div>
            <div class="muted mono project-item-pkg">${esc(p.package_name)}</div>
          </div>
          <div class="project-item-pills">
            <span class="pill pill-blue">${esc(p.language)}</span>
          </div>
        </div>
        <div class="muted mt-8">SDK ${cfg.compile_sdk || 35} · Gradle ${esc(cfg.gradle_version || "8.7")} · AGP ${esc(cfg.agp_version || "8.6.1")} · JDK ${esc(cfg.java_version || "17")}</div>
        <div class="toolbar-row mt-12">
          <button type="button" class="btn ${active ? "btn-secondary" : "btn-primary"} btn-xs" onclick="selectProject('${esc(p.id)}')">${active ? "✓ Active" : "Open"}</button>
          <button type="button" class="btn btn-secondary btn-xs" data-pid="${esc(p.id)}" data-pname="${esc(p.name)}" onclick="duplicateProject(this.dataset.pid, this.dataset.pname)">Duplicate</button>
          <a class="btn btn-ghost btn-xs" href="/api/projects/${esc(p.id)}/export-zip">Export ZIP</a>
          <button type="button" class="btn btn-danger btn-xs" onclick="deleteProject('${esc(p.id)}')">Delete</button>
        </div>

        <!-- Inline Collapsible Project Configuration (Collapsed by Default) -->
        <div class="project-cfg-box ${cfgExpanded ? "expanded" : ""}" data-project-cfg="${esc(p.id)}">
          <button type="button" class="project-cfg-toggle" aria-expanded="${cfgExpanded}" onclick="toggleProjectConfig('${esc(p.id)}')">
            <span class="project-cfg-toggle-left">
              <span class="project-cfg-chevron" aria-hidden="true">▸</span>
              <span>⚙ Project Configuration</span>
            </span>
            <span class="muted">${cfgExpanded ? "Collapse" : "Expand"}</span>
          </button>
          <div class="project-cfg-body">
            <div class="form-grid">
              <div><label>Project Name</label><input class="input" data-cfg-field="name" value="${esc(p.name || "")}" /></div>
              <div><label>Package ID</label><input class="input" data-cfg-field="package_name" value="${esc(p.package_name || "")}" /></div>
              <div><label>Gradle Version</label><input class="input" data-cfg-field="gradle_version" value="${esc(cfg.gradle_version || "8.7")}" /></div>
              <div><label>AGP Version</label><input class="input" data-cfg-field="agp_version" value="${esc(cfg.agp_version || "8.6.1")}" /></div>
              <div><label>Compile SDK</label><input type="number" class="input" data-cfg-field="compile_sdk" value="${cfg.compile_sdk || 35}" /></div>
              <div><label>Target SDK</label><input type="number" class="input" data-cfg-field="target_sdk" value="${cfg.target_sdk || 35}" /></div>
              <div><label>Min SDK</label><input type="number" class="input" data-cfg-field="min_sdk" value="${cfg.min_sdk || 24}" /></div>
              <div><label>Build Tools</label><input class="input" data-cfg-field="build_tools" value="${esc(cfg.build_tools || "35.0.0")}" /></div>
              <div><label>Required Java</label><input class="input" data-cfg-field="java_version" value="${esc(cfg.java_version || "17")}" /></div>
            </div>
            <div class="project-cfg-actions">
              <button type="button" class="btn btn-primary btn-sm" onclick="saveProjectConfig('${esc(p.id)}', this)">💾 Save Configuration</button>
            </div>
          </div>
        </div>
      </div>`;
  }).join("");
}

function toggleProjectConfig(projectId) {
  if (State.expandedProjectConfigIds.has(projectId)) {
    State.expandedProjectConfigIds.delete(projectId);
  } else {
    State.expandedProjectConfigIds.add(projectId);
  }
  renderProjectsList();
}

async function saveProjectConfig(projectId, btnEl) {
  const box = btnEl ? btnEl.closest(".project-cfg-box") : null;
  if (!box) return;
  const val = (field) => {
    const el = box.querySelector(`[data-cfg-field="${field}"]`);
    return el ? el.value : "";
  };
  const r = await api("PUT", `/api/projects/${encodeURIComponent(projectId)}`, {
    name: val("name"),
    package_name: val("package_name"),
    configuration: {
      gradle_version: val("gradle_version"),
      agp_version: val("agp_version"),
      compile_sdk: Number(val("compile_sdk") || 35),
      target_sdk: Number(val("target_sdk") || 35),
      min_sdk: Number(val("min_sdk") || 24),
      build_tools: val("build_tools"),
      java_version: val("java_version")
    }
  });
  toast(r.ok ? "Project configuration updated" : (r.error || "Update failed"));
  if (r.ok) await loadProjects();
}

async function loadProjects() {
  const r = await api("GET", "/api/projects");
  State.projects = r.projects || [];
  if (!State.activeProjectId && State.projects.length) State.activeProjectId = State.projects[0].id;
  if (State.activeProjectId && !State.projects.some(p => p.id === State.activeProjectId)) {
    State.activeProjectId = State.projects.length ? State.projects[0].id : "";
  }
  const sel = document.getElementById("globalProjectSelect");
  sel.innerHTML = State.projects.length
    ? State.projects.map(p => `<option value="${esc(p.id)}" ${p.id === State.activeProjectId ? "selected" : ""}>${esc(p.name)} (${esc(p.language)})</option>`).join("")
    : `<option value="">No projects yet</option>`;

  renderProjectsList();
}

function selectProject(id) {
  State.activeProjectId = id;
  State.activeFilePath = "";
  State.ideExpandedDirs = new Set();
  document.getElementById("globalProjectSelect").value = id;
  renderProjectsList();
  toast("Active project switched");
}

async function duplicateProject(id, name) {
  const r = await api("POST", `/api/projects/${id}/duplicate`, { name: name + " Copy" });
  if (r.ok) { toast("Project duplicated"); loadProjects(); } else toast(r.error || "Duplicate failed");
}

async function deleteProject(id) {
  if (!confirm("Delete this project and its isolated source directory?")) return;
  const r = await api("DELETE", `/api/projects/${id}`);
  if (r.ok) {
    State.expandedProjectConfigIds.delete(id);
    toast("Project deleted");
    loadProjects();
  } else toast(r.error || "Delete failed");
}

// ============================================================================
// 3. VISUAL APP BUILDER (19 COMPONENTS + UNDO/REDO + REAL XML/CODE SYNC)
// ============================================================================
function initVisualPalette() {
  const list = document.getElementById("vbPaletteList");
  list.innerHTML = COMPONENTS_19.map(type => `
    <button class="palette-chip" draggable="true" data-comp-type="${type}" onclick="addVisualComponent('${type}')">${type}</button>
  `).join("");
  list.querySelectorAll(".palette-chip").forEach(ch => {
    ch.addEventListener("dragstart", (e) => e.dataTransfer.setData("text/plain", ch.dataset.compType));
  });
  const canvas = document.getElementById("vbPhoneCanvas");
  canvas.addEventListener("dragover", (e) => e.preventDefault());
  canvas.addEventListener("drop", (e) => {
    e.preventDefault();
    const type = e.dataTransfer.getData("text/plain");
    if (COMPONENTS_19.includes(type)) addVisualComponent(type);
  });
}

async function loadVisualBuilder() {
  const p = getActiveProject();
  if (!p) {
    document.getElementById("vbPhoneCanvas").innerHTML = `<p class="muted">Create or select a project first.</p>`;
    return;
  }
  const r = await api("GET", `/api/projects/${p.id}/visual`);
  if (r.ok && r.schema && r.schema.screens) {
    State.visualSchema = r.schema;
    State.activeScreenIdx = 0;
    State.selectedCompIdx = -1;
    State.undoStack = [];
    State.redoStack = [];
    renderVisualBuilder();
  }
}

function pushUndo() {
  State.undoStack.push(JSON.stringify(State.visualSchema));
  if (State.undoStack.length > 30) State.undoStack.shift();
  State.redoStack = [];
}

function getCurrentScreen() {
  if (!State.visualSchema.screens || !State.visualSchema.screens.length) {
    State.visualSchema.screens = [{ id: "screen_main", name: "MainActivity", layout_file: "activity_main.xml", components: [] }];
  }
  return State.visualSchema.screens[State.activeScreenIdx] || State.visualSchema.screens[0];
}

function addVisualComponent(type) {
  pushUndo();
  const scr = getCurrentScreen();
  const idx = scr.components.length + 1;
  scr.components.push({
    id: type.toLowerCase() + "_" + idx,
    type,
    text: type + " " + idx,
    width: "match_parent",
    height: "wrap_content",
    padding: 12,
    marginBottom: 10
  });
  State.selectedCompIdx = scr.components.length - 1;
  renderVisualBuilder();
}

function moveComponent(idx, delta) {
  const scr = getCurrentScreen();
  const next = idx + delta;
  if (next < 0 || next >= scr.components.length) return;
  pushUndo();
  const tmp = scr.components[idx];
  scr.components[idx] = scr.components[next];
  scr.components[next] = tmp;
  State.selectedCompIdx = next;
  renderVisualBuilder();
}

function removeComponent(idx) {
  pushUndo();
  const scr = getCurrentScreen();
  scr.components.splice(idx, 1);
  State.selectedCompIdx = -1;
  renderVisualBuilder();
}

function renderVisualBuilder() {
  const screens = State.visualSchema.screens || [];
  const sel = document.getElementById("vbScreenSelect");
  sel.innerHTML = screens.map((s, i) => `<option value="${i}" ${i === State.activeScreenIdx ? "selected" : ""}>${esc(s.name)} (${esc(s.layout_file)})</option>`).join("");

  const scr = getCurrentScreen();
  document.getElementById("vbLayoutFileLabel").textContent = scr.layout_file || "activity_main.xml";

  const canvas = document.getElementById("vbPhoneCanvas");
  canvas.innerHTML = scr.components.map((c, i) => `
    <div class="vb-node ${i === State.selectedCompIdx ? "selected" : ""}" onclick="selectVisualComp(${i})">
      <div class="vb-node-type">${esc(c.type)} · #${esc(c.id)}</div>
      <div style="margin-top:4px;font-size:13px">${esc(c.text)}</div>
    </div>`).join("") || `<div class="muted" style="text-align:center;padding:30px">Drop or tap any of the 19 components to design your Android screen.</div>`;

  const hier = document.getElementById("vbHierarchy");
  hier.innerHTML = scr.components.map((c, i) => `
    <div class="hier-item ${i === State.selectedCompIdx ? "selected" : ""}" onclick="selectVisualComp(${i})">
      <span>${esc(c.type)} (${esc(c.id)})</span>
      <span>
        <button class="btn btn-ghost btn-xs" onclick="event.stopPropagation(); moveComponent(${i},-1)">↑</button>
        <button class="btn btn-ghost btn-xs" onclick="event.stopPropagation(); moveComponent(${i},1)">↓</button>
        <button class="btn btn-danger btn-xs" onclick="event.stopPropagation(); removeComponent(${i})">✕</button>
      </span>
    </div>`).join("");

  const props = document.getElementById("vbPropsForm");
  const comp = scr.components[State.selectedCompIdx];
  if (!comp) {
    props.innerHTML = `<p class="muted">Select a component to edit ID, text, width, height, and spacing.</p>`;
  } else {
    props.innerHTML = `
      <div class="form-grid">
        <div><label>View ID</label><input class="input" value="${esc(comp.id)}" onchange="updateCompProp('id', this.value)" /></div>
        <div><label>Text / Hint / Title</label><input class="input" value="${esc(comp.text)}" onchange="updateCompProp('text', this.value)" /></div>
        <div><label>Width</label><input class="input" value="${esc(comp.width)}" onchange="updateCompProp('width', this.value)" /></div>
        <div><label>Height</label><input class="input" value="${esc(comp.height)}" onchange="updateCompProp('height', this.value)" /></div>
        <div><label>Margin Bottom (dp)</label><input type="number" class="input" value="${comp.marginBottom || 10}" onchange="updateCompProp('marginBottom', Number(this.value))" /></div>
      </div>`;
  }
}

function selectVisualComp(idx) {
  State.selectedCompIdx = idx;
  renderVisualBuilder();
}

function updateCompProp(key, val) {
  pushUndo();
  const comp = getCurrentScreen().components[State.selectedCompIdx];
  if (comp) { comp[key] = val; renderVisualBuilder(); }
}

async function syncVisualToCode(overwriteApproved = false) {
  const p = getActiveProject();
  if (!p) return toast("Select a project first");
  const r = await api("POST", `/api/projects/${p.id}/visual`, {
    schema: State.visualSchema,
    overwrite_approved: overwriteApproved
  });
  if (r.requires_approval) {
    const files = (r.modified_files || []).join("\n");
    if (confirm("Custom code was manually edited in:\n" + files + "\n\nOverwrite these files with Visual Builder output?")) {
      return syncVisualToCode(true);
    }
    toast("Preserved custom user code");
    return;
  }
  if (r.ok) toast("Generated real Android XML & Activity code (" + (r.generated_files || []).length + " files)");
  else toast(r.error || "Sync failed");
}

// ============================================================================
// 4. CODE EDITOR (ADVANCED IDE + TOP-RIGHT FOLDER DRAWER)
// ============================================================================
function setSidebarOpen(open) {
  State.sidebarOpen = !!open;
  if (State.sidebarOpen && State.ideDrawerOpen) {
    setIdeFilesDrawerOpen(false);
  }
  const sidebar = document.getElementById("sidebar");
  const backdrop = document.getElementById("sidebarBackdrop");
  const btn = document.getElementById("btnMenuToggle");
  if (sidebar) sidebar.classList.toggle("open", State.sidebarOpen);
  if (backdrop) backdrop.classList.toggle("open", State.sidebarOpen);
  if (btn) btn.setAttribute("aria-expanded", String(State.sidebarOpen));
}

function setIdeFilesDrawerOpen(open) {
  State.ideDrawerOpen = !!open;
  if (State.ideDrawerOpen && State.sidebarOpen) {
    setSidebarOpen(false);
  }
  const drawer = document.getElementById("ideFilesDrawer");
  const backdrop = document.getElementById("ideDrawerBackdrop");
  const btn = document.getElementById("btnIdeFilesDrawer");
  if (drawer) {
    drawer.classList.toggle("open", State.ideDrawerOpen);
    drawer.setAttribute("aria-hidden", String(!State.ideDrawerOpen));
  }
  if (backdrop) backdrop.classList.toggle("open", State.ideDrawerOpen);
  if (btn) btn.setAttribute("aria-expanded", String(State.ideDrawerOpen));
}

function buildIdeFolderTree(entries) {
  const root = { name: "", path: "", type: "dir", children: new Map() };
  const ensureDir = (dirPath) => {
    const parts = String(dirPath || "").split("/").filter(Boolean);
    let cur = root;
    let acc = "";
    for (const part of parts) {
      acc = acc ? (acc + "/" + part) : part;
      let next = cur.children.get(part);
      if (!next || next.type !== "dir") {
        next = { name: part, path: acc, type: "dir", children: new Map() };
        cur.children.set(part, next);
      }
      cur = next;
    }
    return cur;
  };

  for (const item of entries || []) {
    const cleanPath = String(item.path || "").replace(/^\/+|\/+$/g, "");
    if (!cleanPath) continue;
    if (item.type === "dir") {
      ensureDir(cleanPath);
    } else {
      const parts = cleanPath.split("/").filter(Boolean);
      const fileName = parts.pop();
      const parent = ensureDir(parts.join("/"));
      parent.children.set(fileName, {
        name: fileName,
        path: cleanPath,
        type: "file",
        size: item.size || 0
      });
    }
  }
  return root;
}

function expandAncestorFolders(filePath) {
  const parts = String(filePath || "").split("/").filter(Boolean);
  let acc = "";
  for (let i = 0; i < parts.length - 1; i++) {
    acc = acc ? (acc + "/" + parts[i]) : parts[i];
    State.ideExpandedDirs.add(acc);
  }
}

function ideFileIconAndTag(name) {
  const lower = String(name || "").toLowerCase();
  if (lower.endsWith(".kt") || lower.endsWith(".kts")) return { icon: "🟣", tag: "KT" };
  if (lower.endsWith(".java")) return { icon: "☕", tag: "JAVA" };
  if (lower.endsWith(".xml")) return { icon: "🧩", tag: "XML" };
  if (lower.endsWith(".gradle")) return { icon: "🐘", tag: "GRDL" };
  if (lower.endsWith(".json")) return { icon: "🧾", tag: "JSON" };
  if (lower.endsWith(".c") || lower.endsWith(".cpp") || lower.endsWith(".h")) return { icon: "⚙️", tag: "C++" };
  if (lower.endsWith(".sh")) return { icon: "💻", tag: "SH" };
  if (lower.endsWith(".md") || lower.endsWith(".txt")) return { icon: "📝", tag: "DOC" };
  if (lower.endsWith(".html") || lower.endsWith(".css") || lower.endsWith(".js")) return { icon: "🌐", tag: "WEB" };
  return { icon: "📄", tag: "" };
}

function collectAllFolderPaths(node, out) {
  for (const child of node.children.values()) {
    if (child.type === "dir") {
      out.push(child.path);
      collectAllFolderPaths(child, out);
    }
  }
}

function countTreeFiles(node) {
  let n = 0;
  for (const child of node.children.values()) {
    n += child.type === "dir" ? countTreeFiles(child) : 1;
  }
  return n;
}

function filterTreeNode(node, query) {
  if (!query) return node;
  if (node.type === "file") {
    return (node.path.toLowerCase().includes(query) || node.name.toLowerCase().includes(query)) ? node : null;
  }
  const matchedChildren = new Map();
  const folderMatches = node.path && (node.path.toLowerCase().includes(query) || node.name.toLowerCase().includes(query));
  for (const [k, child] of node.children.entries()) {
    if (folderMatches) {
      matchedChildren.set(k, child);
    } else {
      const sub = filterTreeNode(child, query);
      if (sub) matchedChildren.set(k, sub);
    }
  }
  if (matchedChildren.size === 0 && !folderMatches) return null;
  return { name: node.name, path: node.path, type: "dir", children: matchedChildren };
}

function renderFolderNodeHtml(node, forceExpand) {
  const children = Array.from(node.children.values()).sort((a, b) => {
    if (a.type !== b.type) return a.type === "dir" ? -1 : 1;
    return a.name.localeCompare(b.name);
  });

  return children.map(child => {
    if (child.type === "dir") {
      const expanded = forceExpand || State.ideExpandedDirs.has(child.path);
      const count = countTreeFiles(child);
      const encodedPath = encodeURIComponent(child.path);
      return `
        <div class="tree-folder-group">
          <div class="tree-row tree-folder-row" data-folder-path="${esc(encodedPath)}" onclick="toggleIdeFolder(decodeURIComponent(this.dataset.folderPath))">
            <span class="tree-chevron">${expanded ? "▾" : "▸"}</span>
            <span class="tree-icon">${expanded ? "📂" : "📁"}</span>
            <span class="tree-name">${esc(child.name)}</span>
            <span class="tree-count">${count}</span>
          </div>
          <div class="tree-children ${expanded ? "" : "collapsed"}">
            ${renderFolderNodeHtml(child, forceExpand)}
          </div>
        </div>`;
    }
    const active = child.path === State.activeFilePath;
    const meta = ideFileIconAndTag(child.name);
    const encodedPath = encodeURIComponent(child.path);
    return `
      <div class="tree-row tree-file-row ${active ? "active" : ""}" data-file-path="${esc(encodedPath)}" title="${esc(child.path)}" onclick="openIdeFile(decodeURIComponent(this.dataset.filePath), true)">
        <span class="tree-chevron"></span>
        <span class="tree-icon">${meta.icon}</span>
        <span class="tree-name">${esc(child.name)}</span>
        ${meta.tag ? `<span class="tree-ext-tag">${meta.tag}</span>` : ""}
      </div>`;
  }).join("");
}

function toggleIdeFolder(folderPath) {
  if (State.ideExpandedDirs.has(folderPath)) {
    State.ideExpandedDirs.delete(folderPath);
  } else {
    State.ideExpandedDirs.add(folderPath);
  }
  renderIdeFileTree();
}

function renderIdeFileTree() {
  const treeEl = document.getElementById("ideFileTree");
  if (!treeEl) return;
  const p = getActiveProject();
  const labelEl = document.getElementById("ideDrawerProjectLabel");
  const badgeEl = document.getElementById("ideFilesCountBadge");

  const fileEntries = (State.ideFiles || []).filter(f => f.type === "file");
  if (badgeEl) badgeEl.textContent = String(fileEntries.length);
  if (labelEl) {
    labelEl.textContent = p ? `${p.name} · ${fileEntries.length} files` : "No project selected";
  }

  if (!p) {
    treeEl.innerHTML = `<div class="muted" style="padding:12px">Select or create a project to browse files.</div>`;
    return;
  }
  if (!State.ideFiles || !State.ideFiles.length) {
    treeEl.innerHTML = `<div class="muted" style="padding:12px">No files found in this project.</div>`;
    return;
  }

  const rootNode = buildIdeFolderTree(State.ideFiles);
  const query = (State.ideTreeFilter || "").trim().toLowerCase();
  const filtered = query ? filterTreeNode(rootNode, query) : rootNode;
  if (!filtered || filtered.children.size === 0) {
    treeEl.innerHTML = `<div class="muted" style="padding:12px">No files or folders match "${esc(State.ideTreeFilter)}".</div>`;
    return;
  }
  treeEl.innerHTML = `<div class="ide-tree-inner">${renderFolderNodeHtml(filtered, !!query)}</div>`;
}

async function loadFileExplorer() {
  const p = getActiveProject();
  if (!p) {
    State.ideFiles = [];
    renderIdeFileTree();
    return;
  }
  const r = await api("GET", `/api/projects/${p.id}/files`);
  State.ideFiles = r.files || [];

  // Default expand top-level folders on initial project load so the structure is immediately clear
  if (State.ideExpandedDirs.size === 0) {
    const rootNode = buildIdeFolderTree(State.ideFiles);
    for (const child of rootNode.children.values()) {
      if (child.type === "dir") State.ideExpandedDirs.add(child.path);
    }
  }

  const hasCurrent = State.activeFilePath && State.ideFiles.some(f => f.type === "file" && f.path === State.activeFilePath);
  if (!hasCurrent) {
    State.activeFilePath = "";
    const first = State.ideFiles.find(f => f.type === "file" && (f.path.endsWith(".kt") || f.path.endsWith(".java") || f.path.endsWith("build.gradle")));
    if (first) {
      await openIdeFile(first.path, false);
      return;
    }
  } else {
    expandAncestorFolders(State.activeFilePath);
  }
  renderIdeFileTree();
}

let _ideMeasureCtx = null;
function measureMonoLineWidth(line, fontSize) {
  if (!_ideMeasureCtx) {
    const c = document.createElement("canvas");
    _ideMeasureCtx = c.getContext("2d");
  }
  const expanded = line.replace(/\t/g, "    ");
  if (_ideMeasureCtx) {
    _ideMeasureCtx.font = `${fontSize}px ui-monospace, SFMono-Regular, Menlo, Consolas, monospace`;
    return _ideMeasureCtx.measureText(expanded).width;
  }
  return expanded.length * fontSize * 0.62;
}

function applyIdeZoomStyle(fontSize, persist = true) {
  const clamped = Math.max(State.ideMinFontSize, Math.min(State.ideMaxFontSize, Number(fontSize) || State.ideBaseFontSize));
  const rounded = Math.round(clamped * 100) / 100;
  State.ideFontSize = rounded;
  const lineHeightPx = Math.round(rounded * 1.55 * 100) / 100;
  const vp = document.getElementById("ideCodeViewport");
  if (vp) {
    vp.style.setProperty("--ide-font-size", rounded + "px");
    vp.style.setProperty("--ide-line-height", lineHeightPx + "px");
  }
  const pct = Math.round((rounded / State.ideBaseFontSize) * 100);
  const badge = document.getElementById("btnIdeZoomReset");
  if (badge) badge.textContent = pct + "%";
  if (persist) {
    try { localStorage.setItem("apkbuilder_ide_font_size", String(rounded)); } catch (e) {}
  }
  syncIdeCanvasMetrics();
}

function syncIdeCanvasMetrics() {
  const vp = document.getElementById("ideCodeViewport");
  const ta = document.getElementById("ideTextarea");
  const ln = document.getElementById("ideLineNumbers");
  if (!vp || !ta || !ln) return;

  const text = ta.value || "";
  const lines = text.split("\n");
  const lineCount = Math.max(1, lines.length);
  const fontSize = State.ideFontSize || 13;
  const lineHeightPx = Math.round(fontSize * 1.55 * 100) / 100;

  // Measure the true widest line so code flows horizontally according to its own structure
  let maxCharsLine = "";
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].length > maxCharsLine.length) maxCharsLine = lines[i];
  }
  const measuredW = measureMonoLineWidth(maxCharsLine, fontSize) * 1.04 + 160;
  const gutterW = ln.offsetWidth || 50;
  const minTextW = Math.max(260, (vp.clientWidth || 360) - gutterW);
  const finalW = Math.ceil(Math.max(minTextW, measuredW));

  const contentH = Math.ceil(lineCount * lineHeightPx) + 196;
  const finalH = Math.max(vp.clientHeight || 440, contentH);

  ta.style.width = finalW + "px";
  ta.style.height = finalH + "px";
  ln.style.minHeight = finalH + "px";
}

function initIdePinchAndScroll() {
  const vp = document.getElementById("ideCodeViewport");
  const canvas = document.getElementById("ideCodeCanvas");
  const badge = document.getElementById("btnIdeZoomReset");
  if (!vp || !canvas || vp._pinchBound) return;
  vp._pinchBound = true;

  let pinching = false;
  let startDist = 0;
  let startFontSize = State.ideFontSize;
  let startScrollLeft = 0;
  let startScrollTop = 0;
  let startMidX = 0;
  let startMidY = 0;
  let curMidX = 0;
  let curMidY = 0;
  let liveScale = 1;
  let rafId = 0;

  const touchDist = (t1, t2) => Math.hypot(t2.clientX - t1.clientX, t2.clientY - t1.clientY);
  const touchMid = (t1, t2, rect) => ({
    x: ((t1.clientX + t2.clientX) / 2) - rect.left,
    y: ((t1.clientY + t2.clientY) / 2) - rect.top
  });

  const renderPinchFrame = () => {
    rafId = 0;
    if (!pinching) return;
    const dx = curMidX - startMidX;
    const dy = curMidY - startMidY;
    canvas.style.transform = `translate3d(${dx}px, ${dy}px, 0) scale(${liveScale})`;
    if (badge) {
      const pct = Math.round(((startFontSize * liveScale) / State.ideBaseFontSize) * 100);
      badge.textContent = pct + "%";
    }
  };

  vp.addEventListener("touchstart", (e) => {
    if (e.touches.length === 2) {
      e.preventDefault();
      pinching = true;
      const rect = vp.getBoundingClientRect();
      startDist = Math.max(10, touchDist(e.touches[0], e.touches[1]));
      const mid = touchMid(e.touches[0], e.touches[1], rect);
      startMidX = mid.x;
      startMidY = mid.y;
      curMidX = mid.x;
      curMidY = mid.y;
      startFontSize = State.ideFontSize;
      startScrollLeft = vp.scrollLeft;
      startScrollTop = vp.scrollTop;
      liveScale = 1;
      const originX = startScrollLeft + startMidX;
      const originY = startScrollTop + startMidY;
      canvas.style.transformOrigin = `${originX}px ${originY}px`;
      vp.classList.add("pinching");
    }
  }, { passive: false });

  vp.addEventListener("touchmove", (e) => {
    if (!pinching || e.touches.length < 2) return;
    e.preventDefault();
    const rect = vp.getBoundingClientRect();
    const dist = Math.max(10, touchDist(e.touches[0], e.touches[1]));
    const mid = touchMid(e.touches[0], e.touches[1], rect);
    curMidX = mid.x;
    curMidY = mid.y;

    const rawScale = dist / startDist;
    const minScale = State.ideMinFontSize / startFontSize;
    const maxScale = State.ideMaxFontSize / startFontSize;
    liveScale = Math.max(minScale, Math.min(maxScale, rawScale));

    if (!rafId) rafId = requestAnimationFrame(renderPinchFrame);
  }, { passive: false });

  const finishPinch = () => {
    if (!pinching) return;
    pinching = false;
    if (rafId) { cancelAnimationFrame(rafId); rafId = 0; }
    const targetSize = Math.max(State.ideMinFontSize, Math.min(State.ideMaxFontSize, startFontSize * liveScale));
    const committedScale = targetSize / startFontSize;
    const focalContentX = startScrollLeft + startMidX;
    const focalContentY = startScrollTop + startMidY;

    canvas.style.transform = "";
    canvas.style.transformOrigin = "0 0";
    vp.classList.remove("pinching");

    applyIdeZoomStyle(targetSize, true);

    // Anchor scroll position so the exact code under the pinch midpoint stays put
    vp.scrollLeft = Math.max(0, Math.round(focalContentX * committedScale - curMidX));
    vp.scrollTop = Math.max(0, Math.round(focalContentY * committedScale - curMidY));
  };

  vp.addEventListener("touchend", (e) => {
    if (pinching && e.touches.length < 2) finishPinch();
  });
  vp.addEventListener("touchcancel", finishPinch);

  // Desktop / Trackpad Ctrl+Wheel smooth pinch-zoom
  vp.addEventListener("wheel", (e) => {
    if (!e.ctrlKey && !e.metaKey) return;
    e.preventDefault();
    const rect = vp.getBoundingClientRect();
    const mx = e.clientX - rect.left;
    const my = e.clientY - rect.top;
    const oldSize = State.ideFontSize;
    const factor = e.deltaY < 0 ? 1.1 : (1 / 1.1);
    const nextSize = Math.max(State.ideMinFontSize, Math.min(State.ideMaxFontSize, oldSize * factor));
    if (Math.abs(nextSize - oldSize) < 0.05) return;
    const ratio = nextSize / oldSize;
    const fx = vp.scrollLeft + mx;
    const fy = vp.scrollTop + my;
    applyIdeZoomStyle(nextSize, true);
    vp.scrollLeft = Math.max(0, Math.round(fx * ratio - mx));
    vp.scrollTop = Math.max(0, Math.round(fy * ratio - my));
  }, { passive: false });

  window.addEventListener("resize", () => {
    if (State.view === "editor") syncIdeCanvasMetrics();
  });
}

async function openIdeFile(path, closeDrawerAfter = false) {
  const p = getActiveProject();
  if (!p) return;
  const r = await api("GET", `/api/projects/${p.id}/file?path=${encodeURIComponent(path)}`);
  if (!r.ok) return toast(r.error || "Could not open file");
  State.activeFilePath = path;
  expandAncestorFolders(path);
  document.getElementById("ideActiveFile").textContent = path;
  const ext = path.includes(".") ? path.split(".").pop().toUpperCase() : "TEXT";
  document.getElementById("ideLangBadge").textContent = ext;
  const ta = document.getElementById("ideTextarea");
  ta.value = r.content || "";
  updateLineNumbers();
  renderIdeFileTree();
  const vp = document.getElementById("ideCodeViewport");
  if (vp) { vp.scrollTop = 0; vp.scrollLeft = 0; }
  if (closeDrawerAfter) setIdeFilesDrawerOpen(false);
}

function updateLineNumbers() {
  const ta = document.getElementById("ideTextarea");
  const lines = (ta.value.match(/\n/g) || []).length + 1;
  let out = "";
  for (let i = 1; i <= lines; i++) out += i + "\n";
  document.getElementById("ideLineNumbers").textContent = out;
  syncIdeCanvasMetrics();
}

async function saveIdeFile(silent = false) {
  const p = getActiveProject();
  if (!p || !State.activeFilePath) return;
  const content = document.getElementById("ideTextarea").value;
  const r = await api("POST", `/api/projects/${p.id}/file`, { path: State.activeFilePath, content });
  if (r.ok) {
    document.getElementById("ideSaveStatus").textContent = "Saved " + new Date().toLocaleTimeString();
    if (!silent) toast("Saved " + State.activeFilePath);
  }
}

// ============================================================================
// 5. BUILD CENTER & DEDICATED RESOURCE PREPARATION SCREEN
// ============================================================================
function renderBgBuildTopBanner(activeJob) {
  const banner = document.getElementById("bgBuildBanner");
  if (!banner) return;
  if (!activeJob) {
    banner.style.display = "none";
    return;
  }
  banner.style.display = "flex";
  document.getElementById("bgBuildBannerTitle").textContent =
    "Building " + (activeJob.project_name || "Project") + " — " + (activeJob.label || activeJob.state || "Running");
  document.getElementById("bgBuildBannerDetail").textContent =
    activeJob.detail || "Running in background (safe to switch apps or lock screen)";
  document.getElementById("bgBuildBannerPct").textContent = (activeJob.progress || 0) + "%";
}

async function applyActiveBackgroundBuilds(activeList, autoSwitchToBuild = false) {
  const list = Array.isArray(activeList) ? activeList : [];
  if (!list.length) {
    renderBgBuildTopBanner(null);
    // If we were tracking a build that finished while the app was backgrounded, sync its final state & full log
    if (State.activeBuildJobId) {
      const r = await api("GET", `/api/builds/${encodeURIComponent(State.activeBuildJobId)}`);
      if (r.ok && r.build) {
        const st = r.build.status || "";
        if (st === "SUCCESS" || st === "FAILED" || st === "CANCELLED") {
          renderBuildStateBanner(st, st === "SUCCESS" ? "Build Succeeded" : ("Build " + st),
            r.build.error_summary || ("Completed in background (" + st + ")"), st === "SUCCESS" ? 100 : 100);
          await viewBuildLogs(State.activeBuildJobId, false);
          await loadBuildHistory();
        }
      }
    }
    return false;
  }

  const active = list[0];
  State.activeBuildJobId = active.build_job_id;
  if (active.project_id && State.projects.some(p => p.id === active.project_id)) {
    State.activeProjectId = active.project_id;
    const sel = document.getElementById("globalProjectSelect");
    if (sel) sel.value = active.project_id;
  }
  renderBgBuildTopBanner(active);
  renderBuildStateBanner(active.state, active.label, active.detail, active.progress);
  await viewBuildLogs(active.build_job_id, false);
  if (autoSwitchToBuild && State.view !== "build") {
    UI.switchView("build");
  }
  return true;
}

async function syncActiveBackgroundBuild(autoSwitchToBuild = false) {
  try {
    const r = await api("GET", "/api/builds/active");
    if (!r.ok) return false;
    return await applyActiveBackgroundBuilds(r.active_builds || [], autoSwitchToBuild);
  } catch (e) {
    return false;
  }
}

function refreshBackgroundProtectionUi() {
  const bgStrip = document.getElementById("buildBgStrip");
  const stripText = document.getElementById("buildBgStripText");
  const buildBtn = document.getElementById("btnBuildAllowBg");
  const setStatus = document.getElementById("setBgBuildStatus");
  const setBtn = document.getElementById("btnSetAllowBg");

  if (!window.AndroidApkBuilder || typeof window.AndroidApkBuilder.getBackgroundBuildStatus !== "function") {
    if (bgStrip) bgStrip.style.display = "none";
    if (setBtn) setBtn.style.display = "none";
    return;
  }
  try {
    const st = JSON.parse(window.AndroidApkBuilder.getBackgroundBuildStatus() || "{}");
    const unrestricted = !!st.battery_unrestricted;
    const notifOk = st.notifications_enabled !== false;
    const lockTag = st.wake_lock_held ? " · WakeLock Active" : "";
    if (unrestricted && notifOk) {
      // Keep Build Center ultra-clean when background builds are already unrestricted
      if (bgStrip) bgStrip.style.display = "none";
      if (setStatus) setStatus.textContent = "✅ Unrestricted background battery enabled & notifications allowed" + lockTag + ".";
      if (setBtn) setBtn.textContent = "✅ Unrestricted Enabled";
    } else {
      if (bgStrip) bgStrip.style.display = "flex";
      if (stripText) stripText.textContent = "⚠️ Battery optimization may pause background builds.";
      if (buildBtn) buildBtn.style.display = "inline-flex";
      if (setStatus) setStatus.textContent = "⚠️ Battery optimization is restricting background CPU. Tap Allow Unrestricted.";
      if (setBtn) setBtn.textContent = "🔋 Allow Unrestricted";
    }
  } catch (e) {
  }
}

function requestUnrestrictedBackgroundBuilds() {
  if (window.AndroidApkBuilder && typeof window.AndroidApkBuilder.requestIgnoreBatteryOptimizations === "function") {
    window.AndroidApkBuilder.requestIgnoreBatteryOptimizations();
  } else {
    toast("Open Android Settings → Battery → Termux → Unrestricted");
  }
}

window.syncActiveBackgroundBuild = syncActiveBackgroundBuild;
window.refreshBackgroundProtectionUi = refreshBackgroundProtectionUi;

async function loadBuildCenter() {
  const p = getActiveProject();
  const lbl = document.getElementById("buildProjectLabel");
  if (lbl) lbl.textContent = p ? (p.name + " · " + p.package_name) : "No project selected";
  refreshBackgroundProtectionUi();
  await loadBuildHistory();
  const hasRunning = await syncActiveBackgroundBuild(false);
  if (p && !hasRunning) await analyzeRequirementsOnly();
}

async function analyzeRequirementsOnly() {
  const p = getActiveProject();
  if (!p) return toast("Select a project first");
  const buildType = document.getElementById("buildTypeSelect").value;
  const outputFormat = document.getElementById("buildFormatSelect").value;
  const r = await api("POST", `/api/projects/${p.id}/analyze`, { build_type: buildType, output_format: outputFormat });
  if (!r.ok || !r.manifest) return toast(r.error || "Requirement analysis failed");
  renderManifestPreparation(r.manifest);
}

function setBuildPrepCollapsed(collapsed, fromUser = false) {
  State.prepCollapsed = !!collapsed;
  if (fromUser) State.prepUserPinned = true;
  const card = document.getElementById("buildPrepCard");
  const hdr = document.getElementById("buildPrepHeader");
  if (!card) return;
  card.classList.toggle("collapsed", State.prepCollapsed);
  if (hdr) hdr.setAttribute("aria-expanded", String(!State.prepCollapsed));
}

function updateBuildLogMeta(fullText) {
  const text = String(fullText || "");
  const lines = text ? text.split(/\r?\n/).filter(Boolean).length : 0;
  const cntEl = document.getElementById("buildLogLineCount");
  if (cntEl) cntEl.textContent = lines.toLocaleString() + " lines";
}

function extractWhatWentWrongClient(fullText) {
  const raw = String(fullText || "");
  if (!raw.trim()) return "";
  const lines = raw.split(/\r?\n/);
  let failStart = -1;
  for (let i = 0; i < lines.length; i++) {
    const stripped = lines[i].replace(/^\[[A-Z0-9:_-]+\]\s*/, "");
    if (stripped.startsWith("FAILURE: Build failed with an exception")
        || stripped.startsWith("* What went wrong:")
        || stripped.startsWith("* Where:")) {
      failStart = i;
      break;
    }
  }
  const out = [];
  const scanEnd = failStart >= 0 ? failStart : lines.length;
  for (let i = 0; i < scanEnd; i++) {
    const ln = lines[i];
    const stripped = ln.replace(/^\[[A-Z0-9:_-]+\]\s*/, "");
    const low = stripped.toLowerCase();
    const isFailedTask = stripped.startsWith("> Task ") && stripped.endsWith("FAILED");
    const isCompilerErr = stripped.startsWith("e: ")
      || /^\/.+\.(java|kt|c|cpp|h|hpp|xml):\d+.*(error:|ERROR:|fatal error:)/.test(stripped)
      || low.includes("cannot link executable")
      || low.includes("syntax error:")
      || stripped.startsWith("ERROR:")
      || ln.startsWith("[ERROR]")
      || ln.startsWith("[COMPAT:ERROR]");
    if (isFailedTask || isCompilerErr) {
      out.push(ln);
      if (isCompilerErr && !isFailedTask) {
        for (let k = 1; k <= 3 && (i + k) < scanEnd; k++) {
          const nextLn = lines[i + k];
          const nextStripped = nextLn.replace(/^\[[A-Z0-9:_-]+\]\s*/, "");
          if (!nextStripped.trim() || nextStripped.startsWith("> Task ") || nextStripped.startsWith("FAILURE:")) break;
          if (nextStripped.includes("^") || nextStripped.startsWith("  ") || nextStripped.startsWith("\t")
              || nextStripped.startsWith("symbol:") || nextStripped.startsWith("location:")) {
            out.push(nextLn);
            i++;
          } else break;
        }
      }
    }
  }
  if (failStart >= 0) {
    if (out.length) out.push("");
    for (let i = failStart; i < lines.length; i++) out.push(lines[i]);
  } else if (!out.length) {
    for (const ln of lines) {
      if (ln.startsWith("[ERROR]") || ln.includes("BUILD FAILED") || ln.includes("Exception:")) out.push(ln);
    }
  }
  return out.join("\n").trim();
}

function updateWhatWentWrongPanel(reportText) {
  const clean = String(reportText || "").trim();
  State.latestWhatWentWrong = clean;
  const box = document.getElementById("whatWentWrongBox");
  const pre = document.getElementById("whatWentWrongPre");
  const sub = document.getElementById("wwwSubtitle");
  if (!box || !pre) return;
  if (clean) {
    box.style.display = "block";
    pre.textContent = clean;
    const errLines = clean.split(/\r?\n/).length;
    if (sub) sub.textContent = errLines + " lines";
  } else {
    box.style.display = "none";
    pre.textContent = "";
  }
}

function appendBuildLogLine(line) {
  const pre = document.getElementById("buildLogsPre");
  if (!pre) return;
  if (pre.textContent === "No build logs yet." || pre.textContent === "Waiting for real build worker events...") pre.textContent = "";
  const atBottom = (pre.scrollHeight - pre.scrollTop - pre.clientHeight) < 48;
  pre.textContent += line + "\n";
  if (atBottom) pre.scrollTop = pre.scrollHeight;
  updateBuildLogMeta(pre.textContent);

  const low = line.toLowerCase();
  if (line.startsWith("[ERROR]") || line.includes("FAILURE:") || line.includes("* What went wrong:")
      || line.includes("FAILED") || low.includes("error:") || low.includes("cannot link executable")) {
    const extracted = extractWhatWentWrongClient(pre.textContent);
    if (extracted) updateWhatWentWrongPanel(extracted);
  }
}

function renderManifestPreparation(mf) {
  const missing = (mf.missing_resources || []).length;
  const cached = (mf.cached_resources || []).length;
  const total = cached + missing;
  updateGlobalResourceBar(State.cacheStats, missing);
  const sumEl = document.getElementById("prepSummaryCounts");
  if (sumEl) sumEl.textContent = missing > 0 ? `${cached}/${total} cached` : `${total}/${total} cached`;

  const badge = document.getElementById("prepReadinessBadge");
  if (mf.ready_to_build) {
    badge.className = "pill pill-green";
    badge.textContent = "Ready";
  } else {
    badge.className = "pill pill-amber";
    badge.textContent = missing + " missing";
  }

  const compatEl = document.getElementById("prepCompatIssues");
  const issues = mf.compatibility_issues || [];
  compatEl.innerHTML = issues.map(i => `
    <div class="list-row">
      <span><strong>${esc(i.code)}</strong> · ${esc(i.message)}</span>
      <span class="pill ${i.severity === "ERROR" ? "pill-red" : (i.severity === "WARNING" ? "pill-amber" : "pill-blue")}">${esc(i.severity)}</span>
    </div>`).join("");

  const list = document.getElementById("prepItemsList");
  const items = mf.required_resources || [];
  list.innerHTML = items.map(it => {
    const cls = it.classification || "MISSING";
    const reused = cls === "EXACT_MATCH" || cls === "COMPATIBLE_REUSE";
    const label = reused ? "Cached" : (cls === "CORRUPTED" ? "Corrupted" : "Missing");
    const pillCls = reused ? "pill-green" : (cls === "CORRUPTED" ? "pill-red" : "pill-amber");
    return `
      <div class="prep-row">
        <div>
          <strong>${esc(it.resource_name)}</strong>
          <div class="muted">${esc(it.resource_type)} · v${esc(it.required_version)}</div>
        </div>
        <span class="pill ${pillCls}">${label}</span>
      </div>`;
  }).join("");
}

function renderLivePrepRows() {
  const rows = Object.values(State.activePrepRows);
  if (!rows.length) return;
  let readyCnt = 0;
  for (const r of rows) {
    const st = r.status || "WAITING";
    if (st === "CACHED_REUSED" || st === "INSTALLED") readyCnt++;
  }
  const sumEl = document.getElementById("prepSummaryCounts");
  if (sumEl) sumEl.textContent = `${readyCnt}/${rows.length} ready`;

  const list = document.getElementById("prepItemsList");
  list.innerHTML = rows.map(r => {
    const st = r.status || "WAITING";
    const pillCls = (st === "CACHED_REUSED" || st === "INSTALLED") ? "pill-green"
      : (st.includes("FAIL") || st.includes("CORRUPT") ? "pill-red" : "pill-amber");
    const shortSt = st === "CACHED_REUSED" ? "Cached" : (st === "INSTALLED" ? "Installed" : st);
    return `
      <div class="prep-row">
        <div>
          <strong>${esc(r.resource_name)}</strong>
          <div class="muted">${esc(r.resource_type)} · v${esc(r.version)}</div>
        </div>
        <span class="pill ${pillCls}">${esc(shortSt)}</span>
      </div>`;
  }).join("");
}

function renderBuildStateBanner(state, label, detail, progress) {
  document.getElementById("buildStateLabel").textContent = label || state;
  document.getElementById("buildStateDetail").textContent = detail || "";
  const pill = document.getElementById("buildStatePill");
  pill.textContent = state;
  pill.className = "pill " + statusPillClass(state);
  document.getElementById("buildProgressBar").style.width = (progress || 0) + "%";

  const running = !["CREATED", "SUCCESS", "FAILED", "CANCELLED"].includes(state);
  document.getElementById("btnCancelBuild").style.display = running ? "inline-flex" : "none";

  const readyBadge = document.getElementById("prepReadinessBadge");
  if (state === "READY_TO_BUILD" || state === "QUEUED" || state === "COMPILING" || state === "PACKAGING" || state === "SIGNING" || state === "VERIFYING_ARTIFACT" || state === "SUCCESS") {
    readyBadge.className = "pill pill-green";
    readyBadge.textContent = "Ready";
    if (!State.prepUserPinned) setBuildPrepCollapsed(true, false);
  } else if (state === "FAILED") {
    readyBadge.className = "pill pill-red";
    readyBadge.textContent = "Failed";
  }
}

async function startBuild() {
  const p = getActiveProject();
  if (!p) return toast("Create or select a project first");
  State.activePrepRows = {};
  document.getElementById("buildLogsPre").textContent = "";
  updateBuildLogMeta("");
  updateWhatWentWrongPanel("");
  const buildType = document.getElementById("buildTypeSelect").value;
  const outputFormat = document.getElementById("buildFormatSelect").value;
  const r = await api("POST", "/api/builds", { project_id: p.id, build_type: buildType, output_format: outputFormat });
  if (!r.ok) return toast(r.error || "Could not start build");
  State.activeBuildJobId = r.build_job_id;
  UI.switchView("build");
  renderBuildStateBanner("CREATED", "Build Started", "Analyzing project requirements...", 5);
  toast("Build job started: " + r.build_job_id);
}

function setBuildHistoryCollapsed(collapsed) {
  State.historyCollapsed = !!collapsed;
  const card = document.getElementById("buildHistoryCard");
  const hdr = document.getElementById("buildHistoryHeader");
  if (card) card.classList.toggle("collapsed", State.historyCollapsed);
  if (hdr) hdr.setAttribute("aria-expanded", String(!State.historyCollapsed));
  renderBuildHistory();
}

function toggleHistoryArtifactDetails(buildJobId) {
  if (State.expandedHistoryDetailIds.has(buildJobId)) {
    State.expandedHistoryDetailIds.delete(buildJobId);
  } else {
    State.expandedHistoryDetailIds.add(buildJobId);
  }
  renderBuildHistory();
}

function renderBuildHistory() {
  const list = State.buildHistoryItems || [];
  const total = list.length;
  const visible = State.historyCollapsed ? list.slice(0, 1) : list;

  const cntEl = document.getElementById("buildHistoryCount");
  if (cntEl) {
    if (total === 0) cntEl.textContent = "0";
    else if (State.historyCollapsed && total > 1) cntEl.textContent = `1 of ${total}`;
    else cntEl.textContent = String(total);
  }

  document.getElementById("buildHistoryList").innerHTML = visible.length ? visible.map(b => {
    const art = (State.artifactsByBuildJobId || {})[b.id] || null;
    const m = art && art.metadata ? art.metadata : {};
    const storagePath = art ? (art.storage_location || "") : "";
    const fileName = art
      ? (m.file_name || (storagePath ? storagePath.split("/").pop() : "") || (m.app_name ? (m.app_name + "." + (art.artifact_type || "apk")) : art.id))
      : "";
    const artType = art ? (art.artifact_type || b.output_format || "apk") : (b.output_format || "apk");
    const isApk = String(artType).toLowerCase() === "apk";
    const builtAt = art ? (m.build_timestamp || fmtTime(m.build_timestamp_ms || art.created_at)) : fmtTime(b.started_at);
    const detailsOpen = art && State.expandedHistoryDetailIds.has(b.id);
    const perms = (m.requested_permissions || []).join(", ") || "None";

    return `
      <div class="build-history-item ${detailsOpen ? "details-open" : ""}">
        <div class="build-history-head">
          <div class="build-history-info">
            <div class="build-history-title ${art ? "mono" : ""}">
              ${art ? esc(fileName) : `${esc(b.build_type.toUpperCase())} ${esc(b.output_format.toUpperCase())} · <span class="mono">${esc(b.id)}</span>`}
            </div>
            <div class="muted build-history-meta">
              ${esc(builtAt)}${art ? ` · ${fmtBytes(art.file_size)}` : ""} · ${b.cache_hit_count} cached${b.offline_mode ? " · Offline" : ""}
            </div>
            ${b.error_summary ? `<div class="muted build-history-meta" style="color:var(--red)">${esc(b.error_summary)}</div>` : ""}
          </div>
          <span class="pill ${statusPillClass(b.status)}">${esc(b.status)}</span>
        </div>

        <div class="build-history-actions">
          ${art ? `
            <button type="button" class="btn btn-secondary btn-xs" data-art-id="${esc(art.id)}" data-art-type="${esc(artType)}" onclick="installNativeApk(this.dataset.artId, this.dataset.artType)" title="${isApk ? "Install APK on Android" : "AAB bundle — tap to download"}">📲 Install</button>
            <a class="btn btn-primary btn-xs" href="/api/artifacts/${esc(art.id)}/download">⬇ Download</a>
            <button type="button" class="btn btn-ghost btn-xs" data-art-id="${esc(art.id)}" data-art-name="${esc(fileName)}" onclick="renameExportArtifact(this.dataset.artId, this.dataset.artName)">✏️ Rename</button>
            <button type="button" class="btn btn-danger btn-xs" data-art-id="${esc(art.id)}" data-art-name="${esc(fileName)}" data-build-id="${esc(b.id)}" onclick="deleteExportArtifact(this.dataset.artId, this.dataset.artName, this.dataset.buildId)">🗑 Delete</button>
            <button type="button" class="btn btn-ghost btn-xs ${detailsOpen ? "active-toggle" : ""}" onclick="toggleHistoryArtifactDetails('${esc(b.id)}')">${detailsOpen ? "Hide Info" : "Info"}</button>
          ` : ""}
          <button type="button" class="btn btn-ghost btn-xs" onclick="viewBuildLogs('${esc(b.id)}', true)">Logs</button>
          ${b.status === "FAILED" ? `<button type="button" class="btn btn-danger btn-xs" onclick="copyBuildFailureById('${esc(b.id)}', this)">📋 Copy Error</button>` : ""}
        </div>

        ${art ? `
          <div class="history-art-details">
            <div class="export-detail-grid">
              <div class="export-detail-kv">
                <span class="export-detail-k">App Name</span>
                <span class="export-detail-v">${esc(m.app_name || "—")}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">Package</span>
                <span class="export-detail-v mono">${esc(m.package_name || "—")}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">Version &amp; SDK</span>
                <span class="export-detail-v mono">v${esc(m.version_name || "1.0")} (${m.version_code || 1}) · Min ${m.min_sdk || "—"} / Target ${m.target_sdk || "—"}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">Build Job</span>
                <span class="export-detail-v mono">${esc(b.id)}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">SHA-256</span>
                <span class="export-detail-v mono">${esc(art.sha256 || "—")}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">Signing Certificate</span>
                <span class="export-detail-v mono">${esc(m.signing_certificate_sha256 || "Debug / Unsigned")}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">Permissions</span>
                <span class="export-detail-v">${esc(perms)}</span>
              </div>
              <div class="export-detail-kv">
                <span class="export-detail-k">Storage Path</span>
                <span class="export-detail-v mono">${esc(storagePath || "—")}</span>
              </div>
            </div>
          </div>
        ` : ""}
      </div>`;
  }).join("") : `<div class="muted">No builds yet.</div>`;
}

async function loadBuildHistory() {
  const [bRes, aRes] = await Promise.all([api("GET", "/api/builds"), api("GET", "/api/artifacts")]);
  State.buildHistoryItems = bRes.builds || [];
  const byJob = {};
  for (const a of (aRes.artifacts || [])) {
    if (a.build_job_id && !byJob[a.build_job_id]) {
      byJob[a.build_job_id] = a;
    }
  }
  State.artifactsByBuildJobId = byJob;
  renderBuildHistory();
}

async function copyBuildFailureById(buildJobId, btnEl) {
  const r = await api("GET", `/api/builds/${buildJobId}/logs`);
  if (!r.ok) return toast("Could not load build error log");
  const report = (r.what_went_wrong && r.what_went_wrong.trim())
    ? r.what_went_wrong
    : (extractWhatWentWrongClient(r.logs || "") || r.error_summary || r.logs || "");
  await copyTextToClipboard(report, "What Went Wrong", btnEl);
}

async function viewBuildLogs(buildJobId, scrollToCard = false) {
  State.activeBuildJobId = buildJobId;
  const r = await api("GET", `/api/builds/${buildJobId}/logs`);
  if (r.ok) {
    const pre = document.getElementById("buildLogsPre");
    const fullText = r.logs || "(No logs yet)";
    pre.textContent = fullText;
    pre.scrollTop = pre.scrollHeight;
    updateBuildLogMeta(fullText);
    const www = (r.what_went_wrong && r.what_went_wrong.trim())
      ? r.what_went_wrong
      : extractWhatWentWrongClient(fullText);
    updateWhatWentWrongPanel(www);
    if (scrollToCard) {
      document.getElementById("buildLogsCard").scrollIntoView({ behavior: "smooth", block: "start" });
    }
  }
}

// ============================================================================
// 6. RESOURCE MANAGER
// ============================================================================
async function loadResourceManager() {
  const r = await api("GET", "/api/resources");
  if (!r.ok) return;
  State.resources = r.resources || [];
  State.downloads = r.downloads || [];
  const s = r.stats || {};
  updateGlobalResourceBar(s);

  document.getElementById("rmTotalCount").textContent = s.total_cached_resources || 0;
  document.getElementById("rmVerifiedSub").textContent = `${s.verified_resources || 0} verified · ${s.pinned_resources || 0} pinned`;
  document.getElementById("rmStorageUsed").textContent = fmtBytes(s.total_cache_bytes || 0);
  document.getElementById("rmStorageLimit").textContent = "Limit: " + fmtBytes(s.max_cache_bytes || 0) + " · Free: " + fmtBytes(s.available_disk_bytes || 0);
  document.getElementById("rmHitRate").textContent = (s.hit_rate_percent || 0) + "%";
  document.getElementById("rmMissRate").textContent = `Miss rate: ${s.miss_rate_percent || 0}%`;
  document.getElementById("rmActiveDl").textContent = s.downloads_in_progress || 0;
  document.getElementById("rmFailedDl").textContent = `${s.failed_downloads || 0} failed · ${s.reusable_package_types || 0} package types`;

  renderResourceTable();

  document.getElementById("rmDownloadsList").innerHTML = State.downloads.length ? State.downloads.map(d => `
    <div class="list-row">
      <div>
        <strong>${esc(d.resource_name)} (${esc(d.version)})</strong>
        <div class="muted mono">${esc(d.source)} · Retries: ${d.retry_count} · Checksum: ${esc(d.checksum_status)}</div>
        ${d.error_message ? `<div class="muted" style="color:var(--red)">${esc(d.error_message)}</div>` : ""}
      </div>
      <span class="pill ${statusPillClass(d.status)}">${esc(d.status)}</span>
    </div>`).join("") : `<div class="muted">No download jobs recorded yet.</div>`;
}

function renderResourceTable() {
  const q = (document.getElementById("rmSearchInput").value || "").toLowerCase();
  const rows = State.resources.filter(r => !q || (r.resource_name + " " + r.resource_type + " " + r.version).toLowerCase().includes(q));
  document.getElementById("rmResourcesBody").innerHTML = rows.length ? rows.map(r => `
    <tr>
      <td><strong>${esc(r.resource_name)}</strong><div class="muted">${esc(r.resource_type)} · ${esc(r.source_repository)}</div></td>
      <td class="mono">${esc(r.version)}</td>
      <td>${fmtBytes(r.size_bytes)}</td>
      <td>
        <span class="pill ${r.verification_status === "VERIFIED" ? "pill-green" : "pill-red"}">${esc(r.verification_status)}</span>
        <div class="muted mono">${esc((r.checksum || "").slice(0, 14))}…</div>
      </td>
      <td>${r.usage_count || 0} builds<div class="muted">${fmtTime(r.last_used_at)}</div></td>
      <td>
        <div class="toolbar-row">
          <button class="btn btn-ghost btn-xs" onclick="verifyResource('${esc(r.id)}')">Verify</button>
          <button class="btn btn-ghost btn-xs" onclick="togglePinResource('${esc(r.id)}', ${!r.pinned})">${r.pinned ? "📌 Unpin" : "Pin"}</button>
          <button class="btn btn-danger btn-xs" onclick="removeResource('${esc(r.id)}')">Remove</button>
        </div>
      </td>
    </tr>`).join("") : `<tr><td colspan="6" class="muted">No cached resources yet. Start a build to populate the persistent global cache.</td></tr>`;
}

async function verifyResource(id) {
  const r = await api("POST", `/api/resources/${id}/verify`, {});
  toast(r.ok ? "SHA-256 verification passed" : (r.error || "Verification failed"));
  loadResourceManager();
}
async function togglePinResource(id, pinned) {
  const r = await api("POST", `/api/resources/${id}/pin`, { pinned });
  toast(r.ok ? (pinned ? "Resource pinned (protected from cleanup)" : "Resource unpinned") : "Pin update failed");
  loadResourceManager();
}
async function removeResource(id) {
  const r = await api("DELETE", `/api/resources/${id}`);
  toast(r.ok ? "Cached resource removed" : (r.error || "Removal blocked"));
  loadResourceManager();
}

// ============================================================================
// 7. KEYSTORES AND SIGNING & BUILT ARTIFACT ACTIONS
// ============================================================================
async function loadKeystoresAndSigning() {
  const signs = await api("GET", "/api/signing");
  const sList = signs.configs || [];
  document.getElementById("signingConfigsList").innerHTML = sList.length ? sList.map(s => `
    <div class="list-row">
      <div>
        <strong>Alias: ${esc(s.key_alias)}</strong> (${esc(s.project_id)})
        <div class="muted mono">SHA-256: ${esc((s.sha256_fingerprint || "").slice(0, 32))}…</div>
      </div>
      <button type="button" class="btn btn-danger btn-xs" onclick="deleteSigning('${esc(s.id)}')">Delete</button>
    </div>`).join("") : `<div class="muted">No release signing keystores configured yet.</div>`;
}

function installNativeApk(artifactId, artifactType = "apk") {
  if (String(artifactType).toLowerCase() === "aab") {
    toast("Android cannot install raw .aab directly — downloading bundle (build APK to install directly).");
    window.location.href = `/api/artifacts/${encodeURIComponent(artifactId)}/download`;
    return;
  }
  if (window.AndroidApkBuilder && window.AndroidApkBuilder.installArtifact) {
    window.AndroidApkBuilder.installArtifact(artifactId);
  } else {
    window.location.href = `/api/artifacts/${encodeURIComponent(artifactId)}/download`;
  }
}

async function renameExportArtifact(artifactId, currentFileName) {
  const nextName = prompt("Rename APK / AAB file:", currentFileName || "");
  if (nextName === null) return;
  const trimmed = nextName.trim();
  if (!trimmed || trimmed === currentFileName) return;
  const r = await api("POST", `/api/artifacts/${encodeURIComponent(artifactId)}/rename`, { name: trimmed });
  if (r.ok && r.artifact) {
    const newName = (r.artifact.metadata && r.artifact.metadata.file_name) || trimmed;
    toast("Renamed to " + newName);
    await loadBuildHistory();
  } else {
    toast(r.error || "Rename failed");
  }
}

async function deleteExportArtifact(artifactId, currentFileName, buildJobId = "") {
  if (!confirm(`Delete "${currentFileName || artifactId}" permanently from disk?`)) return;
  const r = await api("DELETE", `/api/artifacts/${encodeURIComponent(artifactId)}`);
  if (r.ok) {
    if (buildJobId) State.expandedHistoryDetailIds.delete(buildJobId);
    toast(`Deleted ${currentFileName || "artifact"}${r.freed_bytes ? " (" + fmtBytes(r.freed_bytes) + " freed)" : ""}`);
    await loadBuildHistory();
  } else {
    toast(r.error || "Delete failed");
  }
}

async function deleteSigning(id) {
  await api("DELETE", `/api/signing/${id}`);
  toast("Signing configuration deleted");
  loadKeystoresAndSigning();
}

// ============================================================================
// 8. TEMPLATES, 9. AI ASSISTANT, 10. SETTINGS
// ============================================================================
async function loadTemplates() {
  const r = await api("GET", "/api/templates");
  State.templates = r.templates || [];
  document.getElementById("templatesGrid").innerHTML = State.templates.map(t => `
    <div class="template-item">
      <div class="card-head">
        <strong>${esc(t.title)}</strong>
        <span class="pill pill-blue">${esc(t.language)}</span>
      </div>
      <p class="muted">${esc(t.description)}</p>
      <button class="btn btn-primary btn-sm" onclick="createFromTemplate('${esc(t.id)}','${esc(t.title)}','${esc(t.language)}','${esc(t.ui_framework)}')">Use Template</button>
    </div>`).join("");
}

async function createFromTemplate(id, title, lang, ui) {
  const r = await api("POST", "/api/projects", { name: title.split(" ")[0] + " App", language: lang, ui_framework: ui, template_id: id });
  if (r.ok && r.project) {
    State.activeProjectId = r.project.id;
    await loadProjects();
    toast("Created project from template: " + r.project.name);
    UI.switchView("visual");
  }
}

const THEME_PRESETS = {
  silver_cyan: { theme: "dark", bg: "#323740", line: "#00F0FF", border: "#00F0FF", glow: 65 },
  silver_light: { theme: "light", bg: "#C7CED8", line: "#00B8D9", border: "#00B8D9", glow: 60 },
  silver_violet: { theme: "dark", bg: "#353442", line: "#C084FC", border: "#38BDF8", glow: 72 },
  silver_emerald: { theme: "dark", bg: "#2E3A38", line: "#34F5A8", border: "#34F5A8", glow: 68 }
};

let themePersistTimer = null;

function clampNum(v, min, max) {
  return Math.max(min, Math.min(max, Number(v) || 0));
}

function hexToRgb(hex) {
  const clean = String(hex || "").trim().replace(/^#/, "");
  if (!/^[0-9a-fA-F]{6}$/.test(clean)) return { r: 50, g: 55, b: 64 };
  return {
    r: parseInt(clean.slice(0, 2), 16),
    g: parseInt(clean.slice(2, 4), 16),
    b: parseInt(clean.slice(4, 6), 16)
  };
}

function hexToRgba(hex, alpha) {
  const { r, g, b } = hexToRgb(hex);
  const a = Math.max(0, Math.min(1, Number(alpha) || 0));
  return `rgba(${r}, ${g}, ${b}, ${a.toFixed(3)})`;
}

function hexToHsl(hex) {
  let { r, g, b } = hexToRgb(hex);
  r /= 255; g /= 255; b /= 255;
  const max = Math.max(r, g, b), min = Math.min(r, g, b);
  let h = 0, s = 0;
  const l = (max + min) / 2;
  if (max !== min) {
    const d = max - min;
    s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    if (max === r) h = ((g - b) / d + (g < b ? 6 : 0)) * 60;
    else if (max === g) h = ((b - r) / d + 2) * 60;
    else h = ((r - g) / d + 4) * 60;
  }
  return { h: Math.round(h), s: Math.round(s * 100), l: Math.round(l * 100) };
}

function hslToHex(h, s, l) {
  const hh = ((Number(h) % 360) + 360) % 360;
  const ss = clampNum(s, 0, 100) / 100;
  const ll = clampNum(l, 0, 100) / 100;
  const c = (1 - Math.abs(2 * ll - 1)) * ss;
  const x = c * (1 - Math.abs(((hh / 60) % 2) - 1));
  const m = ll - c / 2;
  let r = 0, g = 0, b = 0;
  if (hh < 60) { r = c; g = x; b = 0; }
  else if (hh < 120) { r = x; g = c; b = 0; }
  else if (hh < 180) { r = 0; g = c; b = x; }
  else if (hh < 240) { r = 0; g = x; b = c; }
  else if (hh < 300) { r = x; g = 0; b = c; }
  else { r = c; g = 0; b = x; }
  const toHex = (v) => Math.round((v + m) * 255).toString(16).padStart(2, "0").toUpperCase();
  return `#${toHex(r)}${toHex(g)}${toHex(b)}`;
}

function loadStoredThemeColors() {
  const theme = localStorage.getItem("apkbuilder_theme") || "dark";
  const def = theme === "light" ? THEME_PRESETS.silver_light : THEME_PRESETS.silver_cyan;
  return {
    theme,
    bg: localStorage.getItem("apkbuilder_bg_color") || def.bg,
    line: localStorage.getItem("apkbuilder_line_color") || def.line,
    border: localStorage.getItem("apkbuilder_border_color") || def.border,
    glow: clampNum(localStorage.getItem("apkbuilder_glow_intensity") ?? def.glow, 0, 100)
  };
}

function syncThemeSlidersFromColors(cfg) {
  const setTriple = (prefix, hex, minL, maxL) => {
    const hsl = hexToHsl(hex);
    const lClamped = clampNum(hsl.l, minL, maxL);
    const elH = document.getElementById("sl" + prefix + "H");
    const elS = document.getElementById("sl" + prefix + "S");
    const elL = document.getElementById("sl" + prefix + "L");
    if (elH) elH.value = hsl.h;
    if (elS) elS.value = hsl.s;
    if (elL) elL.value = lClamped;
    const nH = document.getElementById("num" + prefix + "H");
    const nS = document.getElementById("num" + prefix + "S");
    const nL = document.getElementById("num" + prefix + "L");
    if (nH) nH.textContent = hsl.h + "°";
    if (nS) nS.textContent = hsl.s + "%";
    if (nL) nL.textContent = lClamped + "%";
    const sw = document.getElementById("swatch" + prefix);
    if (sw) sw.style.background = hex;
    const hv = document.getElementById("hex" + prefix + "Val");
    if (hv) hv.textContent = hex.toUpperCase();
  };
  setTriple("Bg", cfg.bg, 6, 90);
  setTriple("Line", cfg.line, 20, 85);
  setTriple("Border", cfg.border, 20, 85);
  const gEl = document.getElementById("slGlowIntensity");
  const gNum = document.getElementById("numGlowIntensity");
  if (gEl) gEl.value = cfg.glow;
  if (gNum) gNum.textContent = cfg.glow + "%";
}

function readThemeColorsFromSliders() {
  const bg = hslToHex(
    document.getElementById("slBgH").value,
    document.getElementById("slBgS").value,
    document.getElementById("slBgL").value
  );
  const line = hslToHex(
    document.getElementById("slLineH").value,
    document.getElementById("slLineS").value,
    document.getElementById("slLineL").value
  );
  const border = hslToHex(
    document.getElementById("slBorderH").value,
    document.getElementById("slBorderS").value,
    document.getElementById("slBorderL").value
  );
  const glow = clampNum(document.getElementById("slGlowIntensity").value, 0, 100);
  const bgHsl = hexToHsl(bg);
  return { theme: bgHsl.l >= 56 ? "light" : "dark", bg, line, border, glow };
}

function applyCustomThemeColors(cfg, persistRemote = false) {
  const bg = /^#[0-9a-fA-F]{6}$/.test(cfg.bg || "") ? cfg.bg.toUpperCase() : "#323740";
  const line = /^#[0-9a-fA-F]{6}$/.test(cfg.line || "") ? cfg.line.toUpperCase() : "#00F0FF";
  const border = /^#[0-9a-fA-F]{6}$/.test(cfg.border || "") ? cfg.border.toUpperCase() : "#00F0FF";
  const glow = clampNum(cfg.glow ?? 65, 0, 100);
  const bgHsl = hexToHsl(bg);
  const isLight = bgHsl.l >= 56;
  const mode = isLight ? "light" : "dark";
  const glowFactor = glow / 100;

  const elevatedBg = hslToHex(bgHsl.h, bgHsl.s, clampNum(bgHsl.l + 4, 6, 95));
  const surfaceBg = hslToHex(bgHsl.h, bgHsl.s, clampNum(bgHsl.l + 3, 6, 94));
  const borderHsl = hexToHsl(border);
  const accentColor = isLight ? hslToHex(borderHsl.h, clampNum(borderHsl.s, 45, 100), clampNum(borderHsl.l, 26, 44)) : border;

  const root = document.documentElement;
  root.setAttribute("data-theme", mode);
  root.style.setProperty("--bg", bg);
  root.style.setProperty("--bg-elevated", elevatedBg);
  root.style.setProperty("--surface", surfaceBg);
  root.style.setProperty("--surface-2", isLight ? "rgba(15, 23, 42, 0.065)" : "rgba(226, 232, 240, 0.09)");
  root.style.setProperty("--text", isLight ? "#0f172a" : "#f8fafc");
  root.style.setProperty("--muted", isLight ? "#334155" : "#cbd5e1");

  root.style.setProperty("--line-hex", line);
  root.style.setProperty("--line-color", hexToRgba(line, isLight ? 0.78 : 0.62));
  root.style.setProperty("--line-soft", hexToRgba(line, isLight ? 0.45 : 0.34));
  root.style.setProperty("--line-glow", hexToRgba(line, 0.62 * glowFactor));

  root.style.setProperty("--border", hexToRgba(border, isLight ? 0.78 : 0.60));
  root.style.setProperty("--border-soft", hexToRgba(border, isLight ? 0.46 : 0.34));
  root.style.setProperty("--neon", border);
  root.style.setProperty("--accent", accentColor);
  root.style.setProperty("--neon-glow", hexToRgba(border, 0.80 * glowFactor));
  root.style.setProperty("--neon-glow-soft", hexToRgba(border, 0.40 * glowFactor));
  root.style.setProperty("--neon-glow-inset", hexToRgba(border, 0.24 * glowFactor));

  localStorage.setItem("apkbuilder_theme", mode);
  localStorage.setItem("apkbuilder_bg_color", bg);
  localStorage.setItem("apkbuilder_line_color", line);
  localStorage.setItem("apkbuilder_border_color", border);
  localStorage.setItem("apkbuilder_glow_intensity", String(glow));

  const setThemeEl = document.getElementById("setTheme");
  if (setThemeEl) setThemeEl.value = mode;
  syncThemeSlidersFromColors({ theme: mode, bg, line, border, glow });

  if (window.AndroidApkBuilder && typeof window.AndroidApkBuilder.enforceBlackStatusBarFromUi === "function") {
    try { window.AndroidApkBuilder.enforceBlackStatusBarFromUi(); } catch (e) {}
  }

  if (persistRemote) {
    clearTimeout(themePersistTimer);
    themePersistTimer = setTimeout(() => {
      api("POST", "/api/settings", {
        theme: mode,
        bg_color: bg,
        line_color: line,
        border_color: border,
        glow_intensity: glow
      });
    }, 220);
  }
}

async function loadSettings() {
  const r = await api("GET", "/api/settings");
  if (!r.ok) return;
  document.getElementById("setTheme").value = r.theme || "dark";
  document.getElementById("setMaxCacheMb").value = r.max_cache_mb || 8192;
  document.getElementById("setBuildTimeout").value = r.build_timeout_sec || 1800;
  document.getElementById("setPreferOffline").value = String(!!r.prefer_offline);
  document.getElementById("setGeminiModel").value = r.gemini_model || "gemini-2.5-flash";
  document.getElementById("setEnvInfo").textContent =
    `Global Cache Dir: ${r.cache_root}\nProjects Root: ${r.projects_root}\nGemini API Key Configured: ${r.has_gemini_api_key ? "Yes" : "No"}`;
  const def = r.theme === "light" ? THEME_PRESETS.silver_light : THEME_PRESETS.silver_cyan;
  applyCustomThemeColors({
    theme: r.theme || "dark",
    bg: r.bg_color || def.bg,
    line: r.line_color || def.line,
    border: r.border_color || def.border,
    glow: r.glow_intensity ?? def.glow
  }, false);
  refreshBackgroundProtectionUi();
  refreshGithubStatusBadgeQuietly();
}

// ============================================================================
// 11. GITHUB INTEGRATION (CONFIG, TEST CONNECTION, REPOS, COMMIT & PUSH, HISTORY)
// ============================================================================
const GH_FILE_WARN_BYTES = 50 * 1024 * 1024;
const GH_MAX_FILE_BYTES = 100 * 1024 * 1024;
const GH_MAX_PUSH_BYTES = 2 * 1024 * 1024 * 1024;

async function refreshGithubStatusBadgeQuietly() {
  try {
    const r = await api("GET", "/api/github/config");
    if (r.ok && r.config) {
      State.ghConfig = r.config;
      updateGithubStatusUi(r.config);
    }
  } catch (e) {}
}

function describeAutoDetectSource(source) {
  const map = {
    git_config: "Auto-detected from project .git/config",
    project_meta: "Auto-detected from imported Git URL",
    github_repo_match: "Auto-matched to project on GitHub",
    single_scoped_repo: "Auto-detected from single-repo PAT",
    github_recent_repo: "Auto-selected latest GitHub repository",
    github_user: "Owner auto-detected from GitHub account"
  };
  return map[source] || "";
}

function updateGithubStatusUi(cfg) {
  const connected = !!(cfg && cfg.connected && cfg.has_token);
  const pill = document.getElementById("ghConnectionPill");
  const tabDot = document.getElementById("ghTabStatusDot");
  const userBadge = document.getElementById("ghUsernameBadge");
  const tokBadge = document.getElementById("ghTokenMaskedBadge");
  const sumEl = document.getElementById("ghStatusSummary");
  const repoPill = document.getElementById("ghActiveRepoPill");
  const brPill = document.getElementById("ghActiveBranchPill");
  const detBadge = document.getElementById("ghAutoDetectSourceBadge");

  const owner = (cfg && cfg.repo_owner) || "";
  const repo = (cfg && cfg.repo_name) || "";
  const branch = (cfg && cfg.branch) || "main";

  if (pill) {
    pill.textContent = connected ? "Connected" : "Disconnected";
    pill.className = "pill " + (connected ? "pill-green" : "pill-red");
  }
  if (tabDot) {
    tabDot.className = "dot " + (connected ? "dot-green" : "dot-red");
  }
  if (userBadge) {
    userBadge.textContent = cfg && cfg.github_username ? ("@" + cfg.github_username) : "";
  }
  if (tokBadge) {
    tokBadge.textContent = cfg && cfg.has_token ? ("Saved: " + (cfg.token_masked || "••••••••")) : "";
  }
  if (repoPill) {
    repoPill.textContent = (owner && repo) ? `Repo: ${owner}/${repo}` : (owner ? `Owner: ${owner} (select repo)` : "Repo: Not detected");
    repoPill.className = "pill mono " + ((owner && repo) ? "pill-blue" : "pill-muted");
  }
  if (brPill) {
    brPill.textContent = `Branch: ${branch}`;
  }
  if (detBadge) {
    const srcText = State.ghDetected && State.ghDetected.auto_filled ? describeAutoDetectSource(State.ghDetected.source) : "";
    detBadge.textContent = srcText;
  }
  if (sumEl) {
    if (connected && owner && repo) {
      sumEl.textContent = `Synchronized with ${owner}/${repo} on branch "${branch}"`;
    } else if (connected) {
      sumEl.textContent = "GitHub connected. Select a repository or click Auto-Detect & Sync.";
    } else if (owner && repo) {
      sumEl.textContent = `Detected ${owner}/${repo} — add your PAT to connect and push.`;
    } else {
      sumEl.textContent = "Connect your GitHub account — repo owner, name, branch, and commits auto-sync across your project.";
    }
  }
}

function populateGithubForm(cfg) {
  if (!cfg) return;
  document.getElementById("ghUsername").value = cfg.github_username || "";
  document.getElementById("ghToken").value = "";
  document.getElementById("ghRepoOwner").value = cfg.repo_owner || "";
  document.getElementById("ghRepoName").value = cfg.repo_name || "";
  document.getElementById("ghRepoUrl").value = cfg.repo_url || (cfg.repo_owner && cfg.repo_name ? `https://github.com/${cfg.repo_owner}/${cfg.repo_name}` : "");
  const br = cfg.branch || "main";
  document.getElementById("ghBranch").value = br;
  document.getElementById("ghPushBranch").value = br;
  const brPreset = document.getElementById("ghBranchPreset");
  if (brPreset) {
    const hasOpt = Array.from(brPreset.options).some(o => o.value === br);
    brPreset.value = hasOpt ? br : "__custom__";
  }
  document.getElementById("ghDefaultMsg").value = cfg.default_commit_message || "Update project files from Hybrid APK Studio";
  const commitMsgEl = document.getElementById("ghCommitMessage");
  if (commitMsgEl && !commitMsgEl.value.trim()) {
    commitMsgEl.value = cfg.default_commit_message || "Update project files from Hybrid APK Studio";
  }
  document.getElementById("ghAuthorName").value = cfg.author_name || "";
  document.getElementById("ghAuthorEmail").value = cfg.author_email || "";
  updateGithubStatusUi(cfg);
}

function renderGithubRepoSummaryFromState() {
  const box = document.getElementById("ghRepoSummaryBox");
  if (!box) return;
  const repoObj = State.ghRepoDetails;
  if (!repoObj) {
    box.style.display = "none";
    return;
  }
  const lc = State.ghLatestCommit;
  box.style.display = "flex";
  box.innerHTML = `
    <div class="card-head" style="margin-bottom:2px">
      <div>
        <strong>${esc(repoObj.full_name)}</strong>
        <span class="pill ${repoObj.private ? "pill-amber" : "pill-blue"}" style="margin-left:6px">${repoObj.private ? "Private" : "Public"}</span>
        <span class="pill pill-green" style="margin-left:4px">Default: ${esc(repoObj.default_branch)}</span>
      </div>
      <a class="btn btn-ghost btn-xs" href="${esc(repoObj.html_url)}" target="_blank" rel="noopener">Open Repo ↗</a>
    </div>
    ${repoObj.description ? `<div class="muted">${esc(repoObj.description)}</div>` : ""}
    <div class="muted">
      ${lc ? `Latest commit on <strong>${esc(repoObj.active_branch)}</strong>: <span class="mono">${esc(lc.short_sha)}</span> — ${esc(lc.subject)} (${esc(lc.author_name || lc.author_login || "Unknown")} · ${fmtTime(lc.date)}) <a href="${esc(lc.html_url)}" target="_blank" rel="noopener" style="color:var(--accent)">View ↗</a>`
        : `No commits yet on branch <strong>${esc(repoObj.active_branch)}</strong>.`}
    </div>`;
}

function renderGithubCommitsFromState() {
  const listEl = document.getElementById("ghCommitHistoryList");
  const lblEl = document.getElementById("ghHistoryBranchLabel");
  if (!listEl) return;
  const cfg = State.ghConfig || {};
  const owner = cfg.repo_owner || "";
  const repo = cfg.repo_name || "";
  const branch = cfg.branch || "main";
  if (lblEl) {
    lblEl.textContent = (owner && repo) ? `${owner}/${repo} · branch: ${branch}` : "Auto-synced with active repository & branch";
  }
  const commits = State.ghCommits || [];
  const cntBadge = document.getElementById("ghTabCommitsBadge");
  if (cntBadge) {
    cntBadge.textContent = String(commits.length);
    cntBadge.style.display = commits.length > 0 ? "inline-flex" : "none";
  }
  if (!commits.length) {
    listEl.innerHTML = `<div class="muted">${(owner && repo) ? `No commits found on branch "${esc(branch)}".` : "Connect a repository to view commit history."}</div>`;
    return;
  }
  listEl.innerHTML = commits.map(c => `
    <div class="gh-commit-row">
      <div class="gh-commit-main">
        <div class="gh-commit-msg">${esc(c.subject || c.message || "(no message)")}</div>
        <div class="gh-commit-meta">
          <span class="pill pill-blue mono">${esc(c.short_sha)}</span>
          <span class="pill pill-muted">${esc(c.branch || branch)}</span>
          <span>${esc(c.author_name || c.author_login || "Unknown")}</span>
          <span class="mono">${c.date ? fmtTime(c.date) : ""}</span>
        </div>
      </div>
      <a class="btn btn-ghost btn-xs" href="${esc(c.html_url)}" target="_blank" rel="noopener">GitHub ↗</a>
    </div>`).join("");
}

function applyUnifiedGithubPayload(r) {
  if (!r) return;
  if (r.detected) State.ghDetected = r.detected;
  if (r.config) {
    State.ghConfig = r.config;
    populateGithubForm(r.config);
  }
  if (Array.isArray(r.repositories)) {
    State.ghRepos = r.repositories;
    renderGithubRepoSelect();
  }
  if (Array.isArray(r.branches)) {
    const activeBr = (r.repository && r.repository.active_branch) || (r.config && r.config.branch) || "main";
    updateBranchDropdowns(r.branches, activeBr);
  }
  if (r.repository !== undefined) {
    State.ghRepoDetails = r.repository || null;
  }
  if (r.latest_commit !== undefined) {
    State.ghLatestCommit = r.latest_commit || null;
  }
  if (Array.isArray(r.commits)) {
    State.ghCommits = r.commits;
  }
  renderGithubRepoSummaryFromState();
  renderGithubCommitsFromState();
  if (State.ghConfig) updateGithubStatusUi(State.ghConfig);
}

function syncGhProjectDropdown() {
  const sel = document.getElementById("ghProjectSelect");
  if (!sel) return;
  const current = State.activeProjectId || sel.value;
  sel.innerHTML = State.projects.length
    ? State.projects.map(p => `<option value="${esc(p.id)}" ${p.id === current ? "selected" : ""}>${esc(p.name)} (${esc(p.language)})</option>`).join("")
    : `<option value="">No projects yet</option>`;
  if (current) sel.value = current;
}

async function syncUnifiedGithubState(options = {}) {
  syncGhProjectDropdown();
  const pid = options.project_id !== undefined
    ? options.project_id
    : ((document.getElementById("ghProjectSelect") && document.getElementById("ghProjectSelect").value) || State.activeProjectId || "");

  const payload = Object.assign({
    project_id: pid,
    auto_detect: options.auto_detect !== false,
    force_detect_repo: !!options.force_detect_repo,
    save: !!options.save
  }, options.overrides || {});

  const r = await api("POST", "/api/github/sync", payload);
  if (r && r.ok) {
    applyUnifiedGithubPayload(r);
  }
  return r;
}

async function loadUnifiedGithubWorkspace(forceDetect = false) {
  syncGhProjectDropdown();
  const btn = document.getElementById("btnGhAutoDetectSync");
  const orig = btn ? btn.textContent : "";
  if (btn) { btn.disabled = true; btn.textContent = "⏳ Syncing..."; }
  try {
    const [syncRes] = await Promise.all([
      syncUnifiedGithubState({ force_detect_repo: forceDetect, auto_detect: true }),
      loadGithubProjectFiles()
    ]);
    if (forceDetect && syncRes && syncRes.ok) {
      const cfg = syncRes.config || {};
      if (cfg.repo_owner && cfg.repo_name) {
        const src = syncRes.detected && syncRes.detected.source ? (" (" + describeAutoDetectSource(syncRes.detected.source) + ")") : "";
        toast(`Synced: ${cfg.repo_owner}/${cfg.repo_name} @ ${cfg.branch || "main"}${src}`);
      } else if (syncRes.warning) {
        toast(syncRes.warning);
      } else {
        toast("GitHub workspace synchronized");
      }
    }
  } finally {
    if (btn) { btn.disabled = false; btn.textContent = orig; }
  }
}

function parseGithubUrlInputs() {
  const urlVal = (document.getElementById("ghRepoUrl").value || "").trim();
  const m = urlVal.match(/^(?:(?:https?|ssh|git):\/\/(?:[^@\/\s]+@)?|(?:git@))?(?:www\.)?github\.com[:\/]([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+?)(?:\.git)?(?:\/.*)?$/i)
    || urlVal.match(/^([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+)$/);
  if (m) {
    const owner = m[1];
    const repo = m[2].replace(/\.git$/i, "");
    document.getElementById("ghRepoOwner").value = owner;
    document.getElementById("ghRepoName").value = repo;
    document.getElementById("ghRepoUrl").value = `https://github.com/${owner}/${repo}`;
    if (State.ghConfig) {
      State.ghConfig.repo_owner = owner;
      State.ghConfig.repo_name = repo;
      State.ghConfig.repo_url = `https://github.com/${owner}/${repo}`;
      updateGithubStatusUi(State.ghConfig);
    }
  }
}

function syncGithubUrlFromOwnerRepo() {
  let o = (document.getElementById("ghRepoOwner").value || "").trim();
  let n = (document.getElementById("ghRepoName").value || "").trim();
  // Support typing "owner/repo" directly into Repo Name
  if (n.includes("/")) {
    const parts = n.split("/").filter(Boolean);
    if (parts.length >= 2) {
      o = parts[parts.length - 2];
      n = parts[parts.length - 1].replace(/\.git$/i, "");
      document.getElementById("ghRepoOwner").value = o;
      document.getElementById("ghRepoName").value = n;
    }
  }
  if (o && n) {
    document.getElementById("ghRepoUrl").value = `https://github.com/${o}/${n}`;
  }
  if (State.ghConfig) {
    State.ghConfig.repo_owner = o;
    State.ghConfig.repo_name = n;
    updateGithubStatusUi(State.ghConfig);
  }
}

async function saveGithubConfig() {
  const btn = document.getElementById("btnGhSaveConfig");
  const orig = btn.textContent;
  btn.disabled = true;
  btn.textContent = "⏳ Saving & Syncing...";
  try {
    parseGithubUrlInputs();
    const pid = (document.getElementById("ghProjectSelect").value || State.activeProjectId || "").trim();
    const r = await syncUnifiedGithubState({
      save: true,
      auto_detect: true,
      project_id: pid,
      overrides: {
        github_username: document.getElementById("ghUsername").value.trim(),
        access_token: document.getElementById("ghToken").value.trim(),
        repo_owner: document.getElementById("ghRepoOwner").value.trim(),
        repo_name: document.getElementById("ghRepoName").value.trim(),
        repo_url: document.getElementById("ghRepoUrl").value.trim(),
        branch: document.getElementById("ghBranch").value.trim() || "main",
        default_commit_message: document.getElementById("ghDefaultMsg").value.trim(),
        author_name: document.getElementById("ghAuthorName").value.trim(),
        author_email: document.getElementById("ghAuthorEmail").value.trim()
      }
    });
    if (r && r.ok && r.config) {
      document.getElementById("ghCommitMessage").value = r.config.default_commit_message || "";
      const target = (r.config.repo_owner && r.config.repo_name) ? ` (${r.config.repo_owner}/${r.config.repo_name})` : "";
      toast("GitHub saved & synchronized" + target);
    } else {
      toast((r && r.error) || "Failed to save GitHub configuration");
    }
  } finally {
    btn.disabled = false;
    btn.textContent = orig;
  }
}

async function testGithubConnection() {
  const btn = document.getElementById("btnGhTestConnection");
  const box = document.getElementById("ghTestResultBox");
  const orig = btn.textContent;
  btn.disabled = true;
  btn.textContent = "⏳ Testing...";
  box.style.display = "flex";
  box.className = "gh-test-result mt-12";
  box.innerHTML = `<div class="muted">Contacting GitHub API to verify token, user, auto-detected repository, and branch...</div>`;

  try {
    const pid = (document.getElementById("ghProjectSelect").value || State.activeProjectId || "").trim();
    const payload = {
      project_id: pid,
      access_token: document.getElementById("ghToken").value.trim(),
      repo_owner: document.getElementById("ghRepoOwner").value.trim(),
      repo_name: document.getElementById("ghRepoName").value.trim(),
      repo_url: document.getElementById("ghRepoUrl").value.trim(),
      branch: document.getElementById("ghBranch").value.trim() || "main"
    };
    const r = await api("POST", "/api/github/test", payload);
    const checks = r.checks || [];
    if (r.authenticated_username) document.getElementById("ghUsername").value = r.authenticated_username;
    if (r.repo_owner) document.getElementById("ghRepoOwner").value = r.repo_owner;
    if (r.repo_name) document.getElementById("ghRepoName").value = r.repo_name;
    syncGithubUrlFromOwnerRepo();

    box.className = "gh-test-result mt-12 " + (r.ok ? "ok" : "err");
    box.innerHTML = `
      <div class="card-head" style="margin-bottom:4px">
        <strong>${r.ok ? "✅ GitHub Connection Successful" : "❌ Connection Check Failed"}</strong>
        <span class="pill ${r.ok ? "pill-green" : "pill-red"}">${r.ok ? "VERIFIED" : esc(r.error_code || "FAILED")}</span>
      </div>
      ${checks.map(c => `
        <div class="gh-check-row">
          <span><strong>${c.ok ? "✓" : "✕"} ${esc(c.label)}</strong></span>
          <span class="muted">${esc(c.detail)}</span>
        </div>`).join("")}
      ${r.error ? `<div class="muted" style="color:var(--red)">${esc(r.error)}</div>` : ""}`;

    if (r.ok) {
      toast("GitHub connection verified (@" + (r.authenticated_username || "ok") + ")");
      // Immediately synchronize repos, branches, latest commit & history across the entire workspace
      await syncUnifiedGithubState({ project_id: pid, auto_detect: true });
    } else {
      toast(r.error || "GitHub connection test failed");
    }
  } finally {
    btn.disabled = false;
    btn.textContent = orig;
  }
}

async function disconnectGithub() {
  if (!confirm("Disconnect GitHub and securely remove your stored Personal Access Token?")) return;
  const r = await api("POST", "/api/github/disconnect", {});
  if (r.ok) {
    State.ghConfig = r.config || null;
    State.ghRepos = [];
    State.ghRepoDetails = null;
    State.ghBranches = [];
    State.ghLatestCommit = null;
    State.ghCommits = [];
    State.ghDetected = null;
    populateGithubForm(r.config || { connected: false, has_token: false, branch: "main" });
    document.getElementById("ghTestResultBox").style.display = "none";
    document.getElementById("ghRepoSummaryBox").style.display = "none";
    document.getElementById("ghRepoSelect").innerHTML = `<option value="">— Select an existing GitHub repository —</option>`;
    renderGithubCommitsFromState();
    toast("GitHub disconnected and credentials wiped");
  } else {
    toast(r.error || "Disconnect failed");
  }
}

async function loadGithubRepositories() {
  const btn = document.getElementById("btnGhLoadRepos");
  const orig = btn.textContent;
  btn.disabled = true;
  btn.textContent = "⏳ Loading...";
  try {
    const q = (document.getElementById("ghRepoSearch").value || "").trim();
    const r = await api("GET", "/api/github/repos" + (q ? ("?q=" + encodeURIComponent(q)) : ""));
    if (!r.ok) {
      toast(r.error || "Failed to load repositories");
      return;
    }
    State.ghRepos = r.repositories || [];
    renderGithubRepoSelect();
    toast(`Loaded ${State.ghRepos.length} GitHub repository(s)`);
  } finally {
    btn.disabled = false;
    btn.textContent = orig;
  }
}

function renderGithubRepoSelect() {
  const sel = document.getElementById("ghRepoSelect");
  if (!sel) return;
  const q = (document.getElementById("ghRepoSearch").value || "").trim().toLowerCase();
  const filtered = State.ghRepos.filter(r => !q || (r.full_name || "").toLowerCase().includes(q) || (r.description || "").toLowerCase().includes(q));
  const curFull = ((document.getElementById("ghRepoOwner").value || "").trim() + "/" + (document.getElementById("ghRepoName").value || "").trim()).toLowerCase();
  sel.innerHTML = `<option value="">— Select from ${filtered.length} repository(s) —</option>`
    + filtered.map(r => `<option value="${esc(r.full_name)}" ${r.full_name.toLowerCase() === curFull ? "selected" : ""}>${esc(r.full_name)} ${r.private ? "🔒" : "🌐"} (${esc(r.default_branch)})</option>`).join("");
}

function updateBranchDropdowns(branches, activeBranch) {
  State.ghBranches = branches || [];
  const names = new Set(["main", "master"]);
  for (const b of State.ghBranches) if (b.name) names.add(b.name);
  if (activeBranch) names.add(activeBranch);

  const switchSel = document.getElementById("ghBranchSwitchSelect");
  if (switchSel) {
    switchSel.innerHTML = Array.from(names).map(n =>
      `<option value="${esc(n)}" ${n === activeBranch ? "selected" : ""}>Branch: ${esc(n)}</option>`).join("");
  }
  const presetSel = document.getElementById("ghBranchPreset");
  if (presetSel) {
    presetSel.innerHTML = Array.from(names).map(n =>
      `<option value="${esc(n)}" ${n === activeBranch ? "selected" : ""}>${esc(n)}</option>`).join("")
      + `<option value="__custom__">Custom...</option>`;
  }
}

async function loadGithubRepoInfo(silent = false) {
  const owner = (document.getElementById("ghRepoOwner").value || "").trim();
  const repo = (document.getElementById("ghRepoName").value || "").trim();
  const branch = (document.getElementById("ghBranch").value || "main").trim();
  if (!owner || !repo) {
    if (!silent) toast("Enter or select a repository first");
    return;
  }
  const box = document.getElementById("ghRepoSummaryBox");
  box.style.display = "flex";
  box.innerHTML = `<div class="muted">Loading repository details for ${esc(owner)}/${esc(repo)}...</div>`;

  const r = await api("GET", `/api/github/repo?owner=${encodeURIComponent(owner)}&repo=${encodeURIComponent(repo)}&branch=${encodeURIComponent(branch)}`);
  if (!r.ok || !r.repository) {
    box.innerHTML = `<div class="muted" style="color:var(--red)">${esc(r.error || "Could not load repository info")}</div>`;
    if (!silent) toast(r.error || "Failed to load repository info");
    return;
  }
  const repoObj = r.repository;
  updateBranchDropdowns(r.branches || [], repoObj.active_branch || branch);
  const lc = r.latest_commit;
  box.innerHTML = `
    <div class="card-head" style="margin-bottom:2px">
      <div>
        <strong>${esc(repoObj.full_name)}</strong>
        <span class="pill ${repoObj.private ? "pill-amber" : "pill-blue"}" style="margin-left:6px">${repoObj.private ? "Private" : "Public"}</span>
        <span class="pill pill-green" style="margin-left:4px">Default: ${esc(repoObj.default_branch)}</span>
      </div>
      <a class="btn btn-ghost btn-xs" href="${esc(repoObj.html_url)}" target="_blank" rel="noopener">Open Repo ↗</a>
    </div>
    ${repoObj.description ? `<div class="muted">${esc(repoObj.description)}</div>` : ""}
    <div class="muted">
      ${lc ? `Latest commit on <strong>${esc(repoObj.active_branch)}</strong>: <span class="mono">${esc(lc.short_sha)}</span> — ${esc(lc.subject)} (${esc(lc.author_name || lc.author_login || "Unknown")} · ${fmtTime(lc.date)}) <a href="${esc(lc.html_url)}" target="_blank" rel="noopener" style="color:var(--accent)">View ↗</a>`
        : `No commits yet on branch <strong>${esc(repoObj.active_branch)}</strong>.`}
    </div>`;
}

async function loadGithubCommits(silent = false) {
  const owner = (document.getElementById("ghRepoOwner").value || "").trim();
  const repo = (document.getElementById("ghRepoName").value || "").trim();
  const branch = (document.getElementById("ghBranch").value || "main").trim();
  const listEl = document.getElementById("ghCommitHistoryList");
  const lblEl = document.getElementById("ghHistoryBranchLabel");

  if (!owner || !repo) {
    if (!silent) toast("Select a repository first");
    return;
  }
  if (lblEl) lblEl.textContent = `${owner}/${repo} · branch: ${branch}`;
  listEl.innerHTML = `<div class="muted">Loading commit history...</div>`;

  const r = await api("GET", `/api/github/commits?owner=${encodeURIComponent(owner)}&repo=${encodeURIComponent(repo)}&branch=${encodeURIComponent(branch)}&per_page=25`);
  if (!r.ok) {
    listEl.innerHTML = `<div class="muted" style="color:var(--red)">${esc(r.error || "Could not load commits")}</div>`;
    if (!silent) toast(r.error || "Failed to load commit history");
    return;
  }
  const commits = r.commits || [];
  if (!commits.length) {
    listEl.innerHTML = `<div class="muted">No commits found on branch "${esc(branch)}".</div>`;
    return;
  }
  listEl.innerHTML = commits.map(c => `
    <div class="gh-commit-row">
      <div class="gh-commit-main">
        <div class="gh-commit-msg">${esc(c.subject || c.message || "(no message)")}</div>
        <div class="gh-commit-meta">
          <span class="pill pill-blue mono">${esc(c.short_sha)}</span>
          <span class="pill pill-muted">${esc(c.branch || branch)}</span>
          <span>${esc(c.author_name || c.author_login || "Unknown")}</span>
          <span class="mono">${c.date ? fmtTime(c.date) : ""}</span>
        </div>
      </div>
      <a class="btn btn-ghost btn-xs" href="${esc(c.html_url)}" target="_blank" rel="noopener">GitHub ↗</a>
    </div>`).join("");
}

async function loadGithubProjectFiles() {
  syncGhProjectDropdown();
  const pid = (document.getElementById("ghProjectSelect").value || State.activeProjectId || "").trim();
  const sub = document.getElementById("ghPushProjectSubtitle");
  const listEl = document.getElementById("ghFilePickerList");
  if (!pid) {
    State.ghProjectFiles = [];
    State.ghStagedPaths = new Set();
    State.ghStageAllActive = false;
    if (sub) sub.textContent = "Create or select a project first to commit files.";
    listEl.innerHTML = `<div class="muted">No project selected.</div>`;
    updateGhStagedSummary();
    return;
  }
  const proj = State.projects.find(p => p.id === pid);
  if (sub && proj) sub.textContent = `Project: ${proj.name} (${proj.package_name})`;
  listEl.innerHTML = `<div class="muted">Scanning all project files...</div>`;

  const r = await api("GET", `/api/projects/${encodeURIComponent(pid)}/git-files`);
  if (!r.ok) {
    listEl.innerHTML = `<div class="muted" style="color:var(--red)">${esc(r.error || "Could not load project files")}</div>`;
    return;
  }
  State.ghProjectFiles = r.files || [];
  const validFiles = new Set(State.ghProjectFiles.filter(f => f.type === "file").map(f => f.path));
  for (const p of Array.from(State.ghStagedPaths)) {
    if (!validFiles.has(p)) State.ghStagedPaths.delete(p);
  }
  renderGhFilePicker();
  updateGhStagedSummary();
}

function renderGhFilePicker() {
  const listEl = document.getElementById("ghFilePickerList");
  if (!listEl) return;
  const q = (document.getElementById("ghFileFilter").value || "").trim().toLowerCase();
  const entries = State.ghProjectFiles.filter(f => !q || f.path.toLowerCase().includes(q));
  if (!entries.length) {
    listEl.innerHTML = `<div class="muted">No matching project files.</div>`;
    return;
  }

  const MAX_DOM_ROWS = 400;
  const shown = entries.slice(0, MAX_DOM_ROWS);
  const fileEntries = State.ghProjectFiles.filter(f => f.type === "file");

  listEl.innerHTML = shown.map(e => {
    if (e.type === "dir") {
      const pfx = e.path + "/";
      const under = fileEntries.filter(f => f.path.startsWith(pfx));
      const stagedUnder = under.filter(f => State.ghStagedPaths.has(f.path)).length;
      const allChecked = under.length > 0 && stagedUnder === under.length;
      return `
        <label class="gh-picker-row">
          <span class="gh-picker-left">
            <input type="checkbox" ${allChecked ? "checked" : ""} data-gh-folder="${esc(e.path)}" onchange="toggleGhFolderStage(this.dataset.ghFolder, this.checked)" />
            <span class="gh-picker-path gh-picker-folder">📁 ${esc(e.path)}/</span>
          </span>
          <span class="muted mono">${stagedUnder}/${under.length}</span>
        </label>`;
    }
    const checked = State.ghStagedPaths.has(e.path);
    const overMax = e.size > GH_MAX_FILE_BYTES;
    const overWarn = !overMax && e.size > GH_FILE_WARN_BYTES;
    const sizeBadge = overMax
      ? `<span class="pill pill-red">${fmtBytes(e.size)} &gt; 100 MiB</span>`
      : (overWarn ? `<span class="pill pill-amber">${fmtBytes(e.size)}</span>` : `<span class="muted mono">${fmtBytes(e.size)}</span>`);
    return `
      <label class="gh-picker-row">
        <span class="gh-picker-left">
          <input type="checkbox" ${checked ? "checked" : ""} data-gh-file="${esc(e.path)}" onchange="toggleGhFileStage(this.dataset.ghFile, this.checked)" />
          <span class="gh-picker-path mono">📄 ${esc(e.path)}</span>
        </span>
        ${sizeBadge}
      </label>`;
  }).join("") + (entries.length > MAX_DOM_ROWS
    ? `<div class="muted" style="padding:6px 4px">Showing ${MAX_DOM_ROWS} of ${entries.length} entries — use Filter to inspect specific files or click <strong>Stage All Files</strong> to stage every file without limit.</div>`
    : "");
}

function toggleGhFileStage(path, checked) {
  if (checked) State.ghStagedPaths.add(path);
  else {
    State.ghStagedPaths.delete(path);
    State.ghStageAllActive = false;
  }
  updateGhStagedSummary();
}

function toggleGhFolderStage(folderPath, checked) {
  const pfx = folderPath + "/";
  for (const f of State.ghProjectFiles) {
    if (f.type === "file" && f.path.startsWith(pfx)) {
      if (checked) State.ghStagedPaths.add(f.path);
      else State.ghStagedPaths.delete(f.path);
    }
  }
  if (!checked) State.ghStageAllActive = false;
  renderGhFilePicker();
  updateGhStagedSummary();
}

function stageAllGhFiles() {
  State.ghStagedPaths = new Set();
  for (const f of State.ghProjectFiles) {
    if (f.type === "file") State.ghStagedPaths.add(f.path);
  }
  State.ghStageAllActive = true;
  renderGhFilePicker();
  updateGhStagedSummary();
  toast(`Staged all ${State.ghStagedPaths.size.toLocaleString()} project files`);
}

function clearAllGhStaged() {
  State.ghStagedPaths = new Set();
  State.ghStageAllActive = false;
  renderGhFilePicker();
  updateGhStagedSummary();
}

function updateGhStagedSummary() {
  const pill = document.getElementById("ghStagedSummaryPill");
  const prev = document.getElementById("ghStagedPreviewList");
  const fileMap = new Map();
  for (const f of State.ghProjectFiles) {
    if (f.type === "file") fileMap.set(f.path, f.size || 0);
  }
  let totalBytes = 0;
  let overLimitCount = 0;
  const stagedArr = [];
  for (const p of State.ghStagedPaths) {
    const sz = fileMap.get(p) || 0;
    totalBytes += sz;
    if (sz > GH_MAX_FILE_BYTES) overLimitCount++;
    stagedArr.push({ path: p, size: sz });
  }
  const overPush = totalBytes > GH_MAX_PUSH_BYTES;
  if (pill) {
    pill.textContent = `${stagedArr.length.toLocaleString()} files · ${fmtBytes(totalBytes)}`;
    pill.className = "pill mono " + ((overLimitCount > 0 || overPush) ? "pill-red" : "pill-blue");
  }
  const tabStaged = document.getElementById("ghTabStagedBadge");
  if (tabStaged) {
    tabStaged.textContent = stagedArr.length.toLocaleString();
    tabStaged.style.display = stagedArr.length > 0 ? "inline-flex" : "none";
  }
  if (prev) {
    if (!stagedArr.length) {
      prev.innerHTML = `<div class="muted">No files staged yet.</div>`;
    } else {
      const MAX_PREVIEW = 200;
      prev.innerHTML = stagedArr.slice(0, MAX_PREVIEW).map(it => `
        <div class="list-row" style="padding:5px 0">
          <div class="mono" style="font-size:11.5px">${esc(it.path)}</div>
          <div class="toolbar-row">
            <span class="muted mono">${fmtBytes(it.size)}</span>
            <button type="button" class="btn btn-ghost btn-xs" data-rm-path="${esc(it.path)}" onclick="toggleGhFileStage(this.dataset.rmPath, false); renderGhFilePicker();">✕</button>
          </div>
        </div>`).join("") + (stagedArr.length > MAX_PREVIEW
          ? `<div class="muted" style="padding:6px 0">+ ${(stagedArr.length - MAX_PREVIEW).toLocaleString()} more staged file(s) ready to commit.</div>`
          : "");
    }
  }
}

function renderGhPushProgress(phase, pct, msg, done, total) {
  const box = document.getElementById("ghPushProgressBox");
  const bar = document.getElementById("ghPushProgressBar");
  const phEl = document.getElementById("ghPushProgressPhase");
  const detEl = document.getElementById("ghPushProgressDetail");
  if (!box) return;
  box.style.display = "block";
  if (bar) bar.style.width = Math.max(0, Math.min(100, pct || 0)) + "%";
  if (phEl) phEl.textContent = phase || "Pushing...";
  if (detEl) detEl.textContent = msg || (total ? `${done}/${total} files` : "");
}

async function commitAndPushToGithub() {
  const pid = (document.getElementById("ghProjectSelect").value || State.activeProjectId || "").trim();
  if (!pid) return toast("Select a project first");
  if (State.ghStagedPaths.size === 0 && !State.ghStageAllActive) {
    return toast("Stage at least one file or click Stage All Files first");
  }
  const owner = (document.getElementById("ghRepoOwner").value || "").trim();
  const repo = (document.getElementById("ghRepoName").value || "").trim();
  const branch = (document.getElementById("ghPushBranch").value || document.getElementById("ghBranch").value || "main").trim();
  const message = (document.getElementById("ghCommitMessage").value || document.getElementById("ghDefaultMsg").value || "Update project files").trim();
  if (!owner || !repo) return toast("Configure GitHub repository owner and name first");

  const btn = document.getElementById("btnGhCommitPush");
  const resBox = document.getElementById("ghCommitResultBox");
  btn.disabled = true;
  btn.textContent = "⏳ Committing & Pushing...";
  resBox.style.display = "none";
  renderGhPushProgress("PREPARING", 3, "Starting GitHub commit & push...", 0, State.ghStagedPaths.size);

  const payload = {
    project_id: pid,
    repo_owner: owner,
    repo_name: repo,
    branch,
    commit_message: message,
    author_name: (document.getElementById("ghAuthorName").value || "").trim(),
    author_email: (document.getElementById("ghAuthorEmail").value || "").trim(),
    create_branch_if_missing: !!document.getElementById("ghCreateBranchCheck").checked
  };
  if (State.ghStageAllActive) {
    payload.stage_all = true;
  } else {
    payload.files = Array.from(State.ghStagedPaths);
  }

  const startRes = await api("POST", "/api/github/commit", payload);
  if (!startRes.ok || !startRes.push_job_id) {
    btn.disabled = false;
    btn.textContent = "🚀 Commit & Push to GitHub";
    renderGhPushProgress("FAILED", 0, startRes.error || "Push failed", 0, 0);
    resBox.style.display = "block";
    resBox.innerHTML = `<div class="www-box"><div class="www-head"><strong>❌ Commit Failed</strong></div><div class="www-pre">${esc(startRes.error || "Unknown error")}</div></div>`;
    return toast(startRes.error || "Commit & push failed");
  }

  State.ghActivePushJobId = startRes.push_job_id;
  if (State.ghPushPollTimer) clearInterval(State.ghPushPollTimer);
  State.ghPushPollTimer = setInterval(async () => {
    const jr = await api("GET", `/api/github/push-jobs/${encodeURIComponent(State.ghActivePushJobId)}`);
    if (!jr) return;
    renderGhPushProgress(jr.phase, jr.progress, jr.message, jr.files_done, jr.files_total);
    if (jr.status === "SUCCESS" || jr.status === "FAILED") {
      clearInterval(State.ghPushPollTimer);
      State.ghPushPollTimer = null;
      btn.disabled = false;
      btn.textContent = "🚀 Commit & Push to GitHub";
      resBox.style.display = "block";
      if (jr.status === "SUCCESS") {
        const warns = (jr.warnings || []).length
          ? `<div class="muted mt-8" style="color:var(--amber)">⚠ ${jr.warnings.map(w => esc(w)).join("<br/>")}</div>`
          : "";
        const transportLabel = jr.transport === "native_git_packfile" ? "⚡ Native Git Packfile" : "⚡ Fast Parallel REST";
        const elapsedSec = jr.elapsed_ms ? ((jr.elapsed_ms / 1000).toFixed(1) + "s") : "";
        const skipped = Number(jr.files_skipped_unchanged || 0);
        const skippedNote = skipped > 0 ? ` · ${skipped.toLocaleString()} unchanged skipped` : "";
        const titleText = jr.already_up_to_date
          ? `✅ Already Up to Date on ${esc(jr.repo_full_name)} (${esc(jr.branch)})`
          : `✅ Committed &amp; Pushed to ${esc(jr.repo_full_name)} (${esc(jr.branch)})`;
        resBox.innerHTML = `
          <div class="banner">
            <div class="card-head" style="margin-bottom:4px">
              <strong>${titleText}</strong>
              <div class="toolbar-row">
                <span class="pill pill-green">${transportLabel}${elapsedSec ? (" · " + elapsedSec) : ""}</span>
                <a class="btn btn-primary btn-xs" href="${esc(jr.commit_url)}" target="_blank" rel="noopener">View Commit on GitHub ↗</a>
              </div>
            </div>
            <div class="muted mono">SHA: ${esc(jr.commit_sha)} · ${Number(jr.files_committed || 0).toLocaleString()} changed${skippedNote} · ${fmtBytes(jr.total_bytes || 0)}</div>
            ${warns}
          </div>`;
        toast(jr.already_up_to_date ? "Already up to date with GitHub!" : ("Pushed commit " + (jr.short_sha || "") + " in " + (elapsedSec || "seconds") + "!"));
        await syncUnifiedGithubState({ project_id: pid, auto_detect: false });
      } else {
        resBox.innerHTML = `
          <div class="www-box">
            <div class="www-head"><strong>❌ Push Failed (${esc(jr.error_code || "ERROR")})</strong></div>
            <div class="www-pre">${esc(jr.error || "Commit failed")}</div>
          </div>`;
        toast(jr.error || "GitHub push failed");
      }
    }
  }, 600);
}

function applyTheme(theme) {
  const preset = theme === "light" ? THEME_PRESETS.silver_light : THEME_PRESETS.silver_cyan;
  const cur = loadStoredThemeColors();
  applyCustomThemeColors({
    theme: preset.theme,
    bg: preset.bg,
    line: cur.line || preset.line,
    border: cur.border || preset.border,
    glow: cur.glow ?? preset.glow
  }, false);
}

function statusPillClass(st) {
  const s = String(st || "").toUpperCase();
  if (s === "SUCCESS" || s === "COMPLETED" || s === "READY_TO_BUILD" || s === "VERIFIED") return "pill-green";
  if (s === "FAILED" || s === "CORRUPTED" || s === "CANCELLED") return "pill-red";
  if (s.includes("DOWNLOAD") || s.includes("COMPIL") || s.includes("VERIFY")) return "pill-amber";
  return "pill-blue";
}

// ============================================================================
// EVENT WIRING
// ============================================================================
document.addEventListener("DOMContentLoaded", async () => {
  applyCustomThemeColors(loadStoredThemeColors(), false);
  initVisualPalette();

  document.querySelectorAll("[data-view]").forEach(b => b.addEventListener("click", () => UI.switchView(b.dataset.view)));
  document.getElementById("btnMenuToggle").onclick = (e) => {
    e.stopPropagation();
    setSidebarOpen(!State.sidebarOpen);
  };
  const sidebarBackdrop = document.getElementById("sidebarBackdrop");
  const closeSidebarOnBackdrop = (e) => {
    e.preventDefault();
    e.stopPropagation();
    setSidebarOpen(false);
  };
  sidebarBackdrop.addEventListener("pointerdown", closeSidebarOnBackdrop);
  sidebarBackdrop.addEventListener("click", closeSidebarOnBackdrop);
  const toggleTheme = () => {
    const next = document.documentElement.getAttribute("data-theme") === "dark" ? "light" : "dark";
    const preset = next === "light" ? THEME_PRESETS.silver_light : THEME_PRESETS.silver_cyan;
    const cur = loadStoredThemeColors();
    applyCustomThemeColors({
      theme: next,
      bg: preset.bg,
      line: cur.line || preset.line,
      border: cur.border || preset.border,
      glow: cur.glow ?? preset.glow
    }, true);
  };
  document.getElementById("btnThemeToggle").onclick = toggleTheme;
  document.getElementById("btnThemeToggleMobile").onclick = toggleTheme;
  document.getElementById("btnOpenTerminal").onclick = () => {
    if (window.AndroidApkBuilder && window.AndroidApkBuilder.openTermuxTerminal) window.AndroidApkBuilder.openTermuxTerminal();
  };
  document.getElementById("globalProjectSelect").onchange = (e) => {
    State.activeProjectId = e.target.value;
    State.activeFilePath = "";
    State.ideExpandedDirs = new Set();
    State.ghStagedPaths = new Set();
    State.ghStageAllActive = false;
    UI.switchView(State.view);
  };
  document.getElementById("btnQuickBuild").onclick = startBuild;

  // Projects actions
  document.getElementById("btnNewProject").onclick = () => UI.openCreateProjectModal();
  document.getElementById("btnConfirmCreateProject").onclick = async () => {
    const r = await api("POST", "/api/projects", {
      name: document.getElementById("npName").value || "My Android App",
      package_name: document.getElementById("npPkg").value,
      language: document.getElementById("npLang").value,
      ui_framework: document.getElementById("npUi").value,
      configuration: {
        compile_sdk: Number(document.getElementById("npSdk").value || 35),
        target_sdk: Number(document.getElementById("npSdk").value || 35),
        java_version: document.getElementById("npJava").value
      }
    });
    if (r.ok && r.project) {
      State.activeProjectId = r.project.id;
      UI.closeModal("createProjectModal");
      await loadProjects();
      toast("Created project: " + r.project.name);
    } else toast(r.error || "Create failed");
  };

  document.getElementById("btnImportZip").onclick = () => document.getElementById("hiddenZipInput").click();
  document.getElementById("hiddenZipInput").onchange = (e) => {
    const file = e.target.files[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = async () => {
      const b64 = String(reader.result).split(",")[1] || "";
      const r = await api("POST", "/api/projects/import-zip", { name: file.name.replace(/\.zip$/i, ""), zip_base64: b64 });
      if (r.ok && r.project) { State.activeProjectId = r.project.id; await loadProjects(); toast("Imported ZIP project!"); }
      else toast(r.error || "ZIP import failed");
    };
    reader.readAsDataURL(file);
  };
  document.getElementById("btnImportGit").onclick = async () => {
    const url = prompt("Enter HTTPS or SSH Git repository URL:");
    if (!url) return;
    const name = prompt("Project name:", "GitAndroidApp") || "GitAndroidApp";
    toast("Cloning Git repository...");
    const r = await api("POST", "/api/projects/import-git", { name, git_url: url });
    if (r.ok && r.project) { State.activeProjectId = r.project.id; await loadProjects(); toast("Imported Git repo!"); }
    else toast(r.error || "Git import failed");
  };

  // Visual Builder
  document.getElementById("vbScreenSelect").onchange = (e) => { State.activeScreenIdx = Number(e.target.value); State.selectedCompIdx = -1; renderVisualBuilder(); };
  document.getElementById("btnVbAddScreen").onclick = () => {
    const name = prompt("New Activity class name:", "DetailsActivity");
    if (!name) return;
    pushUndo();
    State.visualSchema.screens.push({ id: "screen_" + Date.now(), name, layout_file: "activity_" + name.toLowerCase() + ".xml", components: [] });
    State.activeScreenIdx = State.visualSchema.screens.length - 1;
    renderVisualBuilder();
  };
  document.getElementById("btnVbUndo").onclick = () => {
    if (!State.undoStack.length) return;
    State.redoStack.push(JSON.stringify(State.visualSchema));
    State.visualSchema = JSON.parse(State.undoStack.pop());
    renderVisualBuilder();
  };
  document.getElementById("btnVbRedo").onclick = () => {
    if (!State.redoStack.length) return;
    State.undoStack.push(JSON.stringify(State.visualSchema));
    State.visualSchema = JSON.parse(State.redoStack.pop());
    renderVisualBuilder();
  };
  document.getElementById("btnVbSyncCode").onclick = () => syncVisualToCode(false);

  // Code Editor — Containerless Flow, 2D Scroll, Pinch Zoom & Compact Search Toggle
  initIdePinchAndScroll();
  applyIdeZoomStyle(State.ideFontSize, false);
  const ta = document.getElementById("ideTextarea");
  ta.addEventListener("input", () => {
    updateLineNumbers();
    document.getElementById("ideSaveStatus").textContent = "Unsaved changes...";
    clearTimeout(State.autosaveTimer);
    State.autosaveTimer = setTimeout(() => saveIdeFile(true), 1200);
  });
  document.getElementById("btnIdeZoomIn").onclick = () => applyIdeZoomStyle(State.ideFontSize + 1.5, true);
  document.getElementById("btnIdeZoomOut").onclick = () => applyIdeZoomStyle(State.ideFontSize - 1.5, true);
  document.getElementById("btnIdeZoomReset").onclick = () => {
    applyIdeZoomStyle(State.ideBaseFontSize, true);
    toast("Zoom reset to 100%");
  };
  document.getElementById("btnIdeToggleSearch").onclick = function () {
    const bar = document.getElementById("ideSearchBar");
    const open = bar.style.display === "none";
    bar.style.display = open ? "flex" : "none";
    this.setAttribute("aria-expanded", String(open));
    if (open) document.getElementById("ideSearchQuery").focus();
    setTimeout(syncIdeCanvasMetrics, 50);
  };
  document.getElementById("btnIdeSave").onclick = () => saveIdeFile(false);
  const createIdeFileAction = async () => {
    const p = getActiveProject();
    if (!p) return toast("Select a project first");
    const rel = prompt("New relative file path:", "app/src/main/java/NewHelper.kt");
    if (!rel) return;
    const r = await api("POST", `/api/projects/${p.id}/file`, { path: rel, content: "// " + rel + "\n" });
    if (r.ok) { await loadFileExplorer(); openIdeFile(rel, true); }
    else toast(r.error || "Could not create file");
  };
  document.getElementById("btnIdeNewFile").onclick = createIdeFileAction;
  document.getElementById("btnIdeDrawerNewFile").onclick = createIdeFileAction;

  // Separate Top-Right Project Files Drawer Controls
  document.getElementById("btnIdeFilesDrawer").onclick = (e) => {
    e.stopPropagation();
    const next = !State.ideDrawerOpen;
    if (next) loadFileExplorer();
    setIdeFilesDrawerOpen(next);
  };
  document.getElementById("btnCloseIdeDrawer").onclick = () => setIdeFilesDrawerOpen(false);
  const ideDrawerBackdrop = document.getElementById("ideDrawerBackdrop");
  const closeIdeDrawerOnBackdrop = (e) => {
    e.preventDefault();
    e.stopPropagation();
    setIdeFilesDrawerOpen(false);
  };
  ideDrawerBackdrop.addEventListener("pointerdown", closeIdeDrawerOnBackdrop);
  ideDrawerBackdrop.addEventListener("click", closeIdeDrawerOnBackdrop);
  document.getElementById("btnIdeRefreshFiles").onclick = async () => {
    await loadFileExplorer();
    toast("Project files refreshed");
  };
  document.getElementById("ideTreeFilter").oninput = (e) => {
    State.ideTreeFilter = e.target.value || "";
    renderIdeFileTree();
  };
  document.getElementById("btnIdeExpandAll").onclick = () => {
    const allDirs = [];
    collectAllFolderPaths(buildIdeFolderTree(State.ideFiles), allDirs);
    State.ideExpandedDirs = new Set(allDirs);
    renderIdeFileTree();
  };
  document.getElementById("btnIdeCollapseAll").onclick = () => {
    State.ideExpandedDirs = new Set();
    renderIdeFileTree();
  };
  // Universal tap-outside auto-close guard for all drawers & modal backdrops
  document.addEventListener("pointerdown", (e) => {
    const target = e.target;
    if (State.sidebarOpen) {
      const sidebar = document.getElementById("sidebar");
      const menuBtn = document.getElementById("btnMenuToggle");
      if (sidebar && !sidebar.contains(target) && (!menuBtn || !menuBtn.contains(target))) {
        setSidebarOpen(false);
      }
    }
    if (State.ideDrawerOpen) {
      const ideDrawer = document.getElementById("ideFilesDrawer");
      const ideBtn = document.getElementById("btnIdeFilesDrawer");
      if (ideDrawer && !ideDrawer.contains(target) && (!ideBtn || !ideBtn.contains(target))) {
        setIdeFilesDrawerOpen(false);
      }
    }
  }, true);

  const createModal = document.getElementById("createProjectModal");
  if (createModal) {
    createModal.addEventListener("pointerdown", (e) => {
      if (e.target === createModal) UI.closeModal("createProjectModal");
    });
  }

  window.addEventListener("resize", () => {
    if (window.innerWidth > 820 && State.sidebarOpen) setSidebarOpen(false);
  });

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      if (State.ideDrawerOpen) setIdeFilesDrawerOpen(false);
      if (State.sidebarOpen) setSidebarOpen(false);
      if (createModal && createModal.style.display !== "none") UI.closeModal("createProjectModal");
    }
  });
  document.getElementById("btnIdeSearch").onclick = async () => {
    const p = getActiveProject();
    if (!p) return;
    const q = document.getElementById("ideSearchQuery").value;
    const r = await api("POST", `/api/projects/${p.id}/search`, { query: q });
    document.getElementById("ideSearchResults").innerHTML = (r.hits || []).map(h =>
      `<div class="tree-row" onclick="openIdeFile('${esc(h.path)}')">${esc(h.path)}:${h.line} — ${esc(h.preview)}</div>`).join("") || `<div class="muted mt-8">No matches</div>`;
  };
  document.getElementById("btnIdeReplace").onclick = async () => {
    const p = getActiveProject();
    if (!p) return;
    const q = document.getElementById("ideSearchQuery").value;
    const rep = document.getElementById("ideReplaceText").value;
    if (!q || !confirm(`Replace all occurrences of "${q}" with "${rep}" across project?`)) return;
    const r = await api("POST", `/api/projects/${p.id}/search`, { query: q, replace: rep });
    toast("Replaced in " + (r.hits || []).length + " line(s)");
    if (State.activeFilePath) openIdeFile(State.activeFilePath);
  };

  // Build Center
  document.getElementById("btnAnalyzeReqs").onclick = analyzeRequirementsOnly;
  document.getElementById("btnStartBuild").onclick = startBuild;
  document.getElementById("btnCancelBuild").onclick = async () => {
    if (!State.activeBuildJobId) return;
    await api("POST", `/api/builds/${State.activeBuildJobId}/cancel`, {});
    toast("Build cancellation requested");
  };

  // Collapsible Preparation (Collapsed by Default)
  setBuildPrepCollapsed(true, false);
  const togglePrep = () => setBuildPrepCollapsed(!State.prepCollapsed, true);
  document.getElementById("buildPrepHeader").onclick = togglePrep;
  document.getElementById("buildPrepHeader").onkeydown = (e) => {
    if (e.key === "Enter" || e.key === " ") { e.preventDefault(); togglePrep(); }
  };

  // Collapsible History (Collapsed by Default — Shows Latest 1)
  setBuildHistoryCollapsed(true);
  const toggleHistory = () => setBuildHistoryCollapsed(!State.historyCollapsed);
  document.getElementById("buildHistoryHeader").onclick = toggleHistory;
  document.getElementById("buildHistoryHeader").onkeydown = (e) => {
    if (e.key === "Enter" || e.key === " ") { e.preventDefault(); toggleHistory(); }
  };

  // End-to-End Real-Time Build Logs & Direct "What Went Wrong" Copy
  const copyWhatWentWrongHandler = async (btnEl) => {
    let report = State.latestWhatWentWrong || extractWhatWentWrongClient(document.getElementById("buildLogsPre").textContent);
    if (!report && State.activeBuildJobId) {
      const r = await api("GET", `/api/builds/${State.activeBuildJobId}/logs`);
      if (r.ok) {
        report = (r.what_went_wrong && r.what_went_wrong.trim()) ? r.what_went_wrong : extractWhatWentWrongClient(r.logs || "");
      }
    }
    if (!report) {
      return toast("No errors / What Went Wrong block detected in current build log");
    }
    await copyTextToClipboard(report, "What Went Wrong", btnEl);
  };
  document.getElementById("btnCopyWhatWentWrong").onclick = function () { copyWhatWentWrongHandler(this); };

  document.getElementById("btnCopyFullLog").onclick = async function () {
    let text = document.getElementById("buildLogsPre").textContent || "";
    if (State.activeBuildJobId) {
      const r = await api("GET", `/api/builds/${State.activeBuildJobId}/logs`);
      if (r.ok && r.logs && r.logs.length > text.length) text = r.logs;
    }
    await copyTextToClipboard(text, "full build log", this);
  };

  document.getElementById("btnToggleLogWrap").onclick = function () {
    State.logWrap = !State.logWrap;
    document.getElementById("buildLogsPre").classList.toggle("wrap-on", State.logWrap);
    this.classList.toggle("active-toggle", State.logWrap);
  };

  document.getElementById("btnToggleLogExpand").onclick = function () {
    State.logExpanded = !State.logExpanded;
    document.getElementById("buildLogsCard").classList.toggle("expanded-console", State.logExpanded);
    this.textContent = State.logExpanded ? "Compact" : "Expand";
  };

  document.getElementById("btnClearBuildLog").onclick = () => {
    document.getElementById("buildLogsPre").textContent = "";
    updateBuildLogMeta("");
    updateWhatWentWrongPanel("");
  };

  document.getElementById("btnDiagnoseBuildLog").onclick = () => {
    const preText = document.getElementById("buildLogsPre").textContent;
    document.getElementById("aiLogInput").value = State.latestWhatWentWrong || preText;
    UI.switchView("ai");
    document.getElementById("btnAiDiagnose").click();
  };

  // Resource Manager
  document.getElementById("rmSearchInput").oninput = renderResourceTable;
  document.getElementById("btnRmRefresh").onclick = loadResourceManager;
  document.getElementById("btnRmCleanupPlan").onclick = async () => {
    const r = await api("POST", "/api/resources/cleanup-plan", { target_mb: 512 });
    if (r.ok && r.plan) {
      const b = document.getElementById("rmCleanupBanner");
      b.style.display = "block";
      b.textContent = `Recoverable: ${fmtBytes(r.plan.recoverable_bytes)} · Protected (pinned/active): ${r.plan.protected_count} · Candidates: ${(r.plan.recommended_removals || []).length}`;
    }
  };
  document.getElementById("btnRmRunCleanup").onclick = async () => {
    if (!confirm("Remove unused unpinned cached resources via LRU policy?")) return;
    const r = await api("POST", "/api/resources/cleanup", { target_mb: 512 });
    toast(r.ok ? `Removed ${r.removed_count} resource(s), reclaimed ${fmtBytes(r.reclaimed_bytes)}` : "Cleanup failed");
    loadResourceManager();
  };

  // Keystores and Signing
  document.getElementById("btnRefreshSigning").onclick = loadKeystoresAndSigning;
  document.getElementById("btnGenerateKeystore").onclick = async () => {
    const p = getActiveProject();
    if (!p) return toast("Select a project first");
    const r = await api("POST", "/api/signing/generate", {
      project_id: p.id,
      key_alias: document.getElementById("ksAlias").value,
      validity_years: Number(document.getElementById("ksYears").value || 25),
      store_password: document.getElementById("ksStorePass").value,
      key_password: document.getElementById("ksKeyPass").value,
      common_name: document.getElementById("ksCn").value,
      organization: document.getElementById("ksOrg").value
    });
    toast(r.ok ? "Generated isolated release keystore!" : (r.error || "Keystore generation failed"));
    loadKeystoresAndSigning();
  };
  document.getElementById("btnUploadKeystore").onclick = () => {
    const p = getActiveProject();
    const f = document.getElementById("ksUploadFile").files[0];
    if (!p || !f) return toast("Select a project and keystore file");
    const reader = new FileReader();
    reader.onload = async () => {
      const b64 = String(reader.result).split(",")[1] || "";
      const r = await api("POST", "/api/signing/upload", {
        project_id: p.id, file_name: f.name, keystore_base64: b64,
        key_alias: document.getElementById("ksUploadAlias").value,
        store_password: document.getElementById("ksUploadStorePass").value,
        key_password: document.getElementById("ksUploadKeyPass").value
      });
      toast(r.ok ? "Keystore uploaded & certificate verified!" : (r.error || "Upload failed"));
      loadKeystoresAndSigning();
    };
    reader.readAsDataURL(f);
  };

  // AI Assistant
  document.getElementById("btnAiGenerate").onclick = async () => {
    const prompt = document.getElementById("aiPromptInput").value.trim();
    if (!prompt) return toast("Describe the Android app you want to generate");
    const r = await api("POST", "/api/ai/generate", { prompt, language: document.getElementById("aiLangSelect").value });
    if (!r.ok) return toast(r.error || "Generation failed");
    State.activeProjectId = r.project.id;
    await loadProjects();
    const mf = r.requirements_manifest || {};
    document.getElementById("aiGenOutput").innerHTML = `
      <div class="banner">
        <strong>Project Created: ${esc(r.project.name)}</strong> (${esc(r.project.package_name)})
        <div class="muted mt-8">${esc(r.notes)}</div>
        <div class="muted mt-8">Detected: JDK ${esc(mf.java?.required_version)} · Gradle ${esc(mf.gradle?.required_version)} · SDK ${mf.android_sdk?.compile_sdk} · Cached: ${(mf.cached_resources || []).length} · Missing: ${(mf.missing_resources || []).length}</div>
        <div class="toolbar-row mt-8">
          <button class="btn btn-primary btn-xs" onclick="UI.switchView('build')">Review Build Preparation</button>
          <button class="btn btn-secondary btn-xs" onclick="UI.switchView('visual')">Open in Visual Builder</button>
        </div>
      </div>`;
  };
  document.getElementById("btnAiDiagnose").onclick = async () => {
    const log = document.getElementById("aiLogInput").value;
    const r = await api("POST", "/api/ai/diagnose", { build_log: log });
    const diags = r.diagnostics || [];
    document.getElementById("aiDiagOutput").innerHTML = diags.length ? diags.map(d => `
      <div class="list-row">
        <div>
          <span class="pill pill-red">${esc(d.kind.toUpperCase())}</span> <strong>${esc(d.file ? d.file + ":" + d.line : "Gradle")}</strong>
          <div class="mono mt-8">${esc(d.message)}</div>
          <div class="muted mt-8">💡 Fix: ${esc(d.suggested_fix)}</div>
        </div>
      </div>`).join("") : `<div class="muted">${esc(r.summary || "No errors detected.")}</div>`;
  };

  // Theme Color Sliders (live preview + auto-persist for Studio & Termux Shell)
  const onThemeSliderInput = () => {
    const nextCfg = readThemeColorsFromSliders();
    applyCustomThemeColors(nextCfg, true);
  };
  [
    "slBgH", "slBgS", "slBgL",
    "slLineH", "slLineS", "slLineL",
    "slBorderH", "slBorderS", "slBorderL",
    "slGlowIntensity"
  ].forEach(id => {
    const el = document.getElementById(id);
    if (el) el.addEventListener("input", onThemeSliderInput);
  });

  document.getElementById("setTheme").onchange = (e) => {
    const next = e.target.value === "light" ? "light" : "dark";
    const preset = next === "light" ? THEME_PRESETS.silver_light : THEME_PRESETS.silver_cyan;
    const cur = readThemeColorsFromSliders();
    applyCustomThemeColors({
      theme: next,
      bg: preset.bg,
      line: cur.line,
      border: cur.border,
      glow: cur.glow
    }, true);
  };

  document.querySelectorAll("[data-theme-preset]").forEach(btn => {
    btn.addEventListener("click", () => {
      const p = THEME_PRESETS[btn.dataset.themePreset];
      if (!p) return;
      applyCustomThemeColors(p, true);
      toast("Applied preset: " + btn.textContent.trim());
    });
  });

  document.getElementById("btnResetThemeColors").onclick = () => {
    applyCustomThemeColors(THEME_PRESETS.silver_cyan, true);
    toast("Theme colors reset to Silver Grey & Neon Cyan");
  };

  // Projects Tabs & Synchronized GitHub Inner Tabs Event Wiring
  document.querySelectorAll("[data-projects-tab]").forEach(btn => {
    btn.addEventListener("click", () => UI.switchProjectsTab(btn.dataset.projectsTab));
  });
  document.querySelectorAll("[data-gh-tab]").forEach(btn => {
    btn.addEventListener("click", () => UI.switchGithubTab(btn.dataset.ghTab, true));
  });
  document.getElementById("btnGhAutoDetectSync").onclick = () => loadUnifiedGithubWorkspace(true);
  document.getElementById("ghRepoUrl").addEventListener("change", parseGithubUrlInputs);
  document.getElementById("ghRepoUrl").addEventListener("blur", parseGithubUrlInputs);
  document.getElementById("ghRepoOwner").addEventListener("input", syncGithubUrlFromOwnerRepo);
  document.getElementById("ghRepoName").addEventListener("input", syncGithubUrlFromOwnerRepo);

  const syncBranchAcrossWorkspace = (br, persistNow) => {
    const clean = (br || "").trim();
    document.getElementById("ghBranch").value = clean;
    document.getElementById("ghPushBranch").value = clean;
    const sw = document.getElementById("ghBranchSwitchSelect");
    if (sw && Array.from(sw.options).some(o => o.value === clean)) sw.value = clean;
    const bp = document.getElementById("ghBranchPreset");
    if (bp) bp.value = Array.from(bp.options).some(o => o.value === clean) ? clean : "__custom__";
    if (State.ghConfig) {
      State.ghConfig.branch = clean || "main";
      updateGithubStatusUi(State.ghConfig);
    }
    if (persistNow && clean) {
      clearTimeout(State.ghBranchSyncTimer);
      State.ghBranchSyncTimer = setTimeout(() => {
        syncUnifiedGithubState({ save: true, auto_detect: false, overrides: { branch: clean } });
      }, 350);
    }
  };

  document.getElementById("ghBranchPreset").onchange = (e) => {
    if (e.target.value !== "__custom__") {
      syncBranchAcrossWorkspace(e.target.value, true);
    } else {
      document.getElementById("ghBranch").focus();
    }
  };
  document.getElementById("ghBranch").addEventListener("input", (e) => syncBranchAcrossWorkspace(e.target.value, true));
  document.getElementById("ghPushBranch").addEventListener("input", (e) => syncBranchAcrossWorkspace(e.target.value, true));
  document.getElementById("btnGhSaveConfig").onclick = saveGithubConfig;
  document.getElementById("btnGhTestConnection").onclick = testGithubConnection;
  document.getElementById("btnGhDisconnect").onclick = disconnectGithub;
  document.getElementById("btnGhLoadRepos").onclick = loadGithubRepositories;
  document.getElementById("btnGhRefreshRepoInfo").onclick = () => syncUnifiedGithubState({ auto_detect: false });
  document.getElementById("ghRepoSearch").addEventListener("input", renderGithubRepoSelect);
  document.getElementById("ghRepoSelect").onchange = async (e) => {
    const full = e.target.value;
    if (!full) return;
    const found = State.ghRepos.find(r => r.full_name === full);
    const parts = full.split("/");
    const nextOwner = parts[0] || "";
    const nextRepo = parts[1] || "";
    const nextUrl = (found && found.html_url) || `https://github.com/${full}`;
    const nextBr = (found && found.default_branch) || document.getElementById("ghBranch").value || "main";
    // Persist & synchronize repo selection across Config, Repo Info, Commit & Push, and Commit History!
    await syncUnifiedGithubState({
      save: true,
      auto_detect: false,
      overrides: { repo_owner: nextOwner, repo_name: nextRepo, repo_url: nextUrl, branch: nextBr }
    });
    toast(`Switched repository to ${full} (${nextBr})`);
  };
  document.getElementById("ghBranchSwitchSelect").onchange = async (e) => {
    const br = e.target.value;
    if (!br) return;
    await syncUnifiedGithubState({
      save: true,
      auto_detect: false,
      overrides: { branch: br }
    });
    toast(`Switched branch to ${br}`);
  };
  document.getElementById("ghProjectSelect").onchange = async (e) => {
    const pid = e.target.value;
    if (pid) {
      State.activeProjectId = pid;
      const gSel = document.getElementById("globalProjectSelect");
      if (gSel) gSel.value = pid;
    }
    State.ghStagedPaths = new Set();
    State.ghStageAllActive = false;
    await Promise.all([
      syncUnifiedGithubState({ project_id: pid, auto_detect: true, force_detect_repo: true }),
      loadGithubProjectFiles()
    ]);
  };
  document.getElementById("btnGhReloadFiles").onclick = loadGithubProjectFiles;
  document.getElementById("ghFileFilter").addEventListener("input", renderGhFilePicker);
  document.getElementById("btnGhStageAll").onclick = stageAllGhFiles;
  document.getElementById("btnGhClearStaged").onclick = clearAllGhStaged;
  document.getElementById("btnGhToggleStagedPreview").onclick = function () {
    State.ghStagedPreviewOpen = !State.ghStagedPreviewOpen;
    document.getElementById("ghStagedPreviewList").style.display = State.ghStagedPreviewOpen ? "block" : "none";
    this.textContent = State.ghStagedPreviewOpen ? "Hide Preview" : "Show Preview";
  };
  document.getElementById("btnGhCommitPush").onclick = commitAndPushToGithub;
  document.getElementById("btnGhRefreshCommits").onclick = () => loadGithubCommits(false);

  // Settings
  document.getElementById("btnSaveSettings").onclick = async () => {
    const colors = readThemeColorsFromSliders();
    const r = await api("POST", "/api/settings", {
      theme: document.getElementById("setTheme").value,
      bg_color: colors.bg,
      line_color: colors.line,
      border_color: colors.border,
      glow_intensity: colors.glow,
      max_cache_mb: Number(document.getElementById("setMaxCacheMb").value || 8192),
      build_timeout_sec: Number(document.getElementById("setBuildTimeout").value || 1800),
      prefer_offline: document.getElementById("setPreferOffline").value === "true",
      gemini_model: document.getElementById("setGeminiModel").value,
      gemini_api_key: document.getElementById("setGeminiKey").value
    });
    if (r.ok) {
      applyCustomThemeColors(colors, false);
      document.getElementById("setGeminiKey").value = "";
      toast("Settings & theme colors saved");
      loadSettings();
    }
  };

  // Background build controls & app-resume sync
  const openBuildFromBanner = () => UI.switchView("build");
  document.getElementById("bgBuildBanner").onclick = openBuildFromBanner;
  document.getElementById("btnBgBuildOpen").onclick = (e) => { e.stopPropagation(); openBuildFromBanner(); };
  document.getElementById("btnBuildAllowBg").onclick = requestUnrestrictedBackgroundBuilds;
  document.getElementById("btnSetAllowBg").onclick = requestUnrestrictedBackgroundBuilds;

  document.addEventListener("visibilitychange", () => {
    if (document.hidden) {
      // Close SSE cleanly while backgrounded so WebView never leaves a stalled loopback socket;
      // backend Foreground Service keeps compiling and logging to disk uninterrupted.
      disconnectSse();
    } else {
      connectSse();
      syncActiveBackgroundBuild(false);
      refreshBackgroundProtectionUi();
    }
  });
  window.addEventListener("pagehide", disconnectSse);
  window.addEventListener("focus", () => {
    syncActiveBackgroundBuild(false);
    refreshBackgroundProtectionUi();
  });

  // Sync persisted Studio & Termux Shell theme colors on startup
  api("GET", "/api/settings").then(s => {
    if (s && s.ok) {
      const def = s.theme === "light" ? THEME_PRESETS.silver_light : THEME_PRESETS.silver_cyan;
      applyCustomThemeColors({
        theme: s.theme || "dark",
        bg: s.bg_color || def.bg,
        line: s.line_color || def.line,
        border: s.border_color || def.border,
        glow: s.glow_intensity ?? def.glow
      }, false);
    }
  }).catch(() => {});

  connectSse();
  await loadProjects();
  refreshBackgroundProtectionUi();
  refreshGithubStatusBadgeQuietly();

  const initialHash = (window.location.hash || "").replace(/^#/, "");
  const hasBgBuild = await syncActiveBackgroundBuild(!initialHash);
  if (initialHash && document.getElementById("view-" + initialHash)) {
    UI.switchView(initialHash);
  } else if (!hasBgBuild) {
    await loadDashboard();
  }
});
