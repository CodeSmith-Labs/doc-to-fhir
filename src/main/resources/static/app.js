const API_BASE = '/api/v1/extractions';
const POLL_INTERVAL_MS = 1500;
const TENANT_KEY = 'doc-to-fhir.tenant';

const state = {
  tenantId: loadTenant(),
  jobs: [],
  selectedJobId: null,
  selectedJob: null,
  pages: [],
  events: [],
  bundleText: null,
  bundleJobId: null,
  pollTimer: null,
  selectedFile: null,
  lastStatusKey: '',
};

const els = {
  liveStatus: document.getElementById('live-status'),
  tenantForm: document.getElementById('tenant-form'),
  tenantInput: document.getElementById('tenant-input'),
  uploadTenantBadge: document.getElementById('upload-tenant-badge'),
  refreshJobsBtn: document.getElementById('refresh-jobs-btn'),
  jobFilterInput: document.getElementById('job-filter-input'),
  jobsList: document.getElementById('jobs-list'),
  uploadForm: document.getElementById('upload-form'),
  dropzone: document.getElementById('dropzone'),
  fileInput: document.getElementById('pdf-file-input'),
  selectedFilePill: document.getElementById('selected-file-pill'),
  selectedFileName: document.getElementById('selected-file-name'),
  selectedFileSize: document.getElementById('selected-file-size'),
  clearFileBtn: document.getElementById('clear-file-btn'),
  uploadError: document.getElementById('upload-error'),
  uploadNotice: document.getElementById('upload-notice'),
  uploadSubmitBtn: document.getElementById('upload-submit-btn'),
  uploadBtnLabel: document.getElementById('upload-btn-label'),
  monitorSection: document.getElementById('monitor-section'),
  emptyMonitorState: document.getElementById('empty-monitor-state'),
  monitorHeading: document.getElementById('monitor-heading'),
  jobStatusBadge: document.getElementById('job-status-badge'),
  jobTriageBadge: document.getElementById('job-triage-badge'),
  jobFilename: document.getElementById('job-filename'),
  jobIdDisplay: document.getElementById('job-id-display'),
  jobUpdatedAt: document.getElementById('job-updated-at'),
  autoPollToggle: document.getElementById('auto-poll-toggle'),
  refreshJobBtn: document.getElementById('refresh-job-btn'),
  retryJobBtn: document.getElementById('retry-job-btn'),
  pageProgress: document.getElementById('page-progress'),
  pageProgressText: document.getElementById('page-progress-text'),
  kpiConfidence: document.getElementById('kpi-confidence'),
  kpiRetries: document.getElementById('kpi-retries'),
  kpiWarnings: document.getElementById('kpi-warnings'),
  kpiIssues: document.getElementById('kpi-issues'),
  stepper: document.getElementById('pipeline-stepper'),
  jobErrorBanner: document.getElementById('job-error-banner'),
  pagesTbody: document.getElementById('pages-tbody'),
  eventsTimeline: document.getElementById('events-timeline'),
  bundleSummary: document.getElementById('bundle-summary'),
  copyBundleBtn: document.getElementById('copy-bundle-btn'),
  downloadBundleBtn: document.getElementById('download-bundle-btn'),
  bundleEmptyMsg: document.getElementById('bundle-empty-msg'),
  bundleViewer: document.getElementById('bundle-viewer'),
  bundleCode: document.getElementById('bundle-code'),
  warningsList: document.getElementById('warnings-list'),
  validationIssuesList: document.getElementById('validation-issues-list'),
};

const tabs = [...document.querySelectorAll('[role="tab"]')];
const panels = [...document.querySelectorAll('[role="tabpanel"]')];

function loadTenant() {
  try {
    const saved = localStorage.getItem(TENANT_KEY);
    if (saved && /^[A-Za-z0-9._-]{1,64}$/.test(saved)) return saved;
  } catch { /* ignore storage errors */ }
  return 'default';
}

function saveTenant(tenant) {
  state.tenantId = tenant;
  try { localStorage.setItem(TENANT_KEY, tenant); } catch { /* ignore */ }
  els.tenantInput.value = tenant;
  els.uploadTenantBadge.textContent = '';
  els.uploadTenantBadge.append('Tenant: ');
  const code = document.createElement('code');
  code.textContent = tenant;
  els.uploadTenantBadge.append(code);
}

function announce(msg) {
  els.liveStatus.textContent = '';
  requestAnimationFrame(() => { els.liveStatus.textContent = msg; });
}

function headers() {
  return { 'X-Tenant-Id': state.tenantId };
}

function formatBytes(bytes) {
  if (!Number.isFinite(bytes)) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function formatTime(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString(undefined, {
    hour: '2-digit', minute: '2-digit', second: '2-digit',
    month: 'short', day: 'numeric',
  });
}

function badgeClass(status) {
  switch (status) {
    case 'COMPLETED':
    case 'AUTO_APPROVED':
      return 'badge-completed';
    case 'NEEDS_REVIEW':
      return 'badge-review';
    case 'FAILED':
    case 'FAILED_DLQ':
      return 'badge-failed';
    case 'PROCESSING':
      return 'badge-processing';
    case 'PENDING':
      return 'badge-pending';
    default:
      return 'badge-neutral';
  }
}

function isTerminal(status) {
  return status === 'COMPLETED' || status === 'NEEDS_REVIEW' || status === 'FAILED';
}

function showInline(el, msg) {
  if (!msg) {
    el.hidden = true;
    el.textContent = '';
    return;
  }
  el.textContent = msg;
  el.hidden = false;
}

function setSelectedFile(file) {
  state.selectedFile = file;
  showInline(els.uploadError, '');
  if (!file) {
    els.fileInput.value = '';
    els.selectedFilePill.hidden = true;
    return;
  }
  els.selectedFileName.textContent = file.name;
  els.selectedFileSize.textContent = formatBytes(file.size);
  els.selectedFilePill.hidden = false;
}

function selectTab(selectedTab, moveFocus = false) {
  tabs.forEach((tab, idx) => {
    const isSelected = tab === selectedTab;
    tab.ariaSelected = String(isSelected);
    tab.tabIndex = isSelected ? 0 : -1;
    const panel = panels[idx];
    if (isSelected) {
      panel.hidden = false;
      panel.tabIndex = 0;
    } else {
      panel.hidden = 'until-found';
      panel.removeAttribute('tabindex');
    }
  });
  if (moveFocus) selectedTab.focus();
  if (selectedTab.id === 'tab-bundle' && state.selectedJob) {
    maybeLoadBundle(state.selectedJob);
  }
}

tabs.forEach((tab, idx) => {
  tab.addEventListener('click', () => selectTab(tab));
  tab.addEventListener('keydown', (e) => {
    let nextIdx = null;
    if (e.key === 'ArrowRight') nextIdx = (idx + 1) % tabs.length;
    else if (e.key === 'ArrowLeft') nextIdx = (idx - 1 + tabs.length) % tabs.length;
    else if (e.key === 'Home') nextIdx = 0;
    else if (e.key === 'End') nextIdx = tabs.length - 1;
    if (nextIdx !== null) {
      e.preventDefault();
      selectTab(tabs[nextIdx], true);
    }
  });
});

panels.forEach((panel, idx) => {
  panel.addEventListener('beforematch', () => selectTab(tabs[idx]));
});

els.tenantForm.addEventListener('submit', async (e) => {
  e.preventDefault();
  const raw = els.tenantInput.value.trim();
  if (!/^[A-Za-z0-9._-]{1,64}$/.test(raw)) {
    els.tenantInput.setAttribute('aria-invalid', 'true');
    announce('Invalid tenant ID.');
    return;
  }
  els.tenantInput.removeAttribute('aria-invalid');
  saveTenant(raw);
  stopPolling();
  state.selectedJobId = null;
  state.selectedJob = null;
  state.bundleText = null;
  state.bundleJobId = null;
  renderMonitorVisibility();
  await loadJobs();
  announce(`Switched to tenant ${raw}`);
});

els.tenantInput.addEventListener('input', () => els.tenantInput.removeAttribute('aria-invalid'));

els.fileInput.addEventListener('change', () => {
  const file = els.fileInput.files?.[0] ?? null;
  setSelectedFile(file);
});

els.clearFileBtn.addEventListener('click', () => setSelectedFile(null));

['dragenter', 'dragover'].forEach((evt) => {
  els.dropzone.addEventListener(evt, (e) => {
    e.preventDefault();
    els.dropzone.classList.add('is-dragover');
  });
});

['dragleave', 'drop'].forEach((evt) => {
  els.dropzone.addEventListener(evt, (e) => {
    e.preventDefault();
    els.dropzone.classList.remove('is-dragover');
  });
});

els.dropzone.addEventListener('drop', (e) => {
  const file = e.dataTransfer?.files?.[0] ?? null;
  if (!file) return;
  try {
    const dt = new DataTransfer();
    dt.items.add(file);
    els.fileInput.files = dt.files;
  } catch { /* fallback uses state.selectedFile */ }
  setSelectedFile(file);
});

els.uploadForm.addEventListener('submit', async (e) => {
  e.preventDefault();
  showInline(els.uploadError, '');
  showInline(els.uploadNotice, '');

  const file = state.selectedFile || els.fileInput.files?.[0] || null;
  if (!file) {
    showInline(els.uploadError, 'Please select a PDF file before starting extraction.');
    els.fileInput.focus();
    return;
  }
  if (!file.name.toLowerCase().endsWith('.pdf') && file.type !== 'application/pdf') {
    showInline(els.uploadError, 'Only PDF documents (.pdf) are supported.');
    return;
  }

  const formData = new FormData();
  formData.append('file', file);

  els.uploadSubmitBtn.disabled = true;
  els.uploadBtnLabel.textContent = 'Uploading…';

  try {
    const res = await fetch(API_BASE, {
      method: 'POST',
      headers: headers(),
      body: formData,
    });
    const payload = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(payload.error || `Upload failed (HTTP ${res.status})`);
    }

    if (payload.duplicate) {
      showInline(els.uploadNotice, `Duplicate detected (SHA-256 match for tenant "${state.tenantId}"). Opened existing job ${payload.jobId}.`);
      announce('Duplicate PDF detected; opened existing job.');
    } else {
      showInline(els.uploadNotice, `Job ${payload.jobId} queued (${payload.status}). Tracking live progress below.`);
      announce(`Job queued. Tracking extraction progress.`);
    }

    setSelectedFile(null);
    state.selectedJobId = payload.jobId;
    state.bundleText = null;
    state.bundleJobId = null;
    await Promise.all([loadJobs(), refreshSelectedJob(true)]);
    els.monitorHeading.focus();
  } catch (err) {
    showInline(els.uploadError, err.message || 'Upload failed.');
    announce(`Upload failed: ${err.message}`);
  } finally {
    els.uploadSubmitBtn.disabled = false;
    els.uploadBtnLabel.textContent = 'Start Extraction';
  }
});

els.refreshJobsBtn.addEventListener('click', () => loadJobs());
els.jobFilterInput.addEventListener('input', () => renderJobsList());
els.refreshJobBtn.addEventListener('click', () => refreshSelectedJob(false));
els.autoPollToggle.addEventListener('change', () => {
  if (els.autoPollToggle.checked && state.selectedJob && !isTerminal(state.selectedJob.status)) {
    schedulePolling();
  } else {
    stopPolling();
  }
});

els.retryJobBtn.addEventListener('click', async () => {
  if (!state.selectedJobId) return;
  els.retryJobBtn.disabled = true;
  try {
    const res = await fetch(`${API_BASE}/${state.selectedJobId}/retry`, {
      method: 'POST',
      headers: headers(),
    });
    const payload = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(payload.error || `Retry failed (HTTP ${res.status})`);
    }
    showInline(els.jobErrorBanner, '');
    announce('Retry requested. Resuming failed or pending pages.');
    await Promise.all([loadJobs(), refreshSelectedJob(false)]);
  } catch (err) {
    showInline(els.jobErrorBanner, err.message || 'Could not retry job.');
  } finally {
    els.retryJobBtn.disabled = false;
  }
});

els.copyBundleBtn.addEventListener('click', async () => {
  if (!state.bundleText) return;
  try {
    await navigator.clipboard.writeText(state.bundleText);
    const prev = els.copyBundleBtn.textContent;
    els.copyBundleBtn.textContent = 'Copied';
    setTimeout(() => { els.copyBundleBtn.textContent = prev; }, 1600);
    announce('FHIR bundle JSON copied to clipboard.');
  } catch {
    announce('Clipboard copy failed.');
  }
});

els.downloadBundleBtn.addEventListener('click', () => {
  if (!state.bundleText || !state.selectedJob) return;
  const blob = new Blob([state.bundleText], { type: 'application/fhir+json' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  const baseName = state.selectedJob.filename.replace(/\.pdf$/i, '') || 'bundle';
  a.href = url;
  a.download = `${baseName}-fhir-r4-bundle.json`;
  document.body.append(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
});

async function loadJobs() {
  try {
    const res = await fetch(API_BASE, { headers: headers() });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    state.jobs = await res.json();
    renderJobsList();
    if (!state.selectedJobId && state.jobs.length > 0) {
      const fromHash = location.hash.replace('#job=', '').trim();
      const matched = fromHash && state.jobs.find((j) => j.jobId === fromHash);
      state.selectedJobId = matched ? matched.jobId : state.jobs[0].jobId;
      await refreshSelectedJob(false);
    }
  } catch (err) {
    els.jobsList.textContent = '';
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = `Could not load jobs (${err.message}).`;
    els.jobsList.append(li);
  }
}

function renderJobsList() {
  const filter = els.jobFilterInput.value.trim().toLowerCase();
  const filtered = filter
    ? state.jobs.filter((j) =>
        j.filename.toLowerCase().includes(filter) ||
        j.status.toLowerCase().includes(filter) ||
        (j.triageOutcome || '').toLowerCase().includes(filter))
    : state.jobs;

  els.jobsList.textContent = '';
  if (filtered.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = filter ? 'No jobs match your filter.' : 'No extraction jobs for this tenant yet.';
    els.jobsList.append(li);
    return;
  }

  for (const job of filtered) {
    const li = document.createElement('li');
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'job-item-btn';
    if (job.jobId === state.selectedJobId) btn.setAttribute('aria-current', 'true');

    const top = document.createElement('div');
    top.className = 'job-item-top';

    const name = document.createElement('span');
    name.className = 'job-item-name';
    name.textContent = job.filename;

    const badge = document.createElement('span');
    badge.className = `badge ${badgeClass(job.status)}`;
    badge.textContent = job.status;

    top.append(name, badge);

    const sub = document.createElement('div');
    sub.className = 'job-item-sub';
    const progress = document.createElement('span');
    progress.textContent = job.totalPages > 0
      ? `${job.completedPages}/${job.totalPages} pages`
      : job.status === 'FAILED'
        ? (job.triageOutcome === 'FAILED_DLQ' ? 'DLQ · 0 pages' : 'Failed')
        : 'Pending pages';
    const time = document.createElement('span');
    time.textContent = formatTime(job.updatedAt);
    sub.append(progress, time);

    btn.append(top, sub);
    btn.addEventListener('click', async () => {
      state.selectedJobId = job.jobId;
      state.bundleText = null;
      state.bundleJobId = null;
      history.replaceState(null, '', `#job=${job.jobId}`);
      renderJobsList();
      await refreshSelectedJob(true);
    });

    li.append(btn);
    els.jobsList.append(li);
  }
}

function stopPolling() {
  if (state.pollTimer) {
    clearTimeout(state.pollTimer);
    state.pollTimer = null;
  }
}

function schedulePolling() {
  stopPolling();
  if (!els.autoPollToggle.checked || !state.selectedJobId) return;
  state.pollTimer = setTimeout(() => refreshSelectedJob(false), POLL_INTERVAL_MS);
}

function renderMonitorVisibility() {
  const hasJob = Boolean(state.selectedJob);
  els.monitorSection.hidden = !hasJob;
  els.emptyMonitorState.hidden = hasJob;
}

async function refreshSelectedJob(resetBundleView) {
  if (!state.selectedJobId) {
    renderMonitorVisibility();
    return;
  }
  const jobId = state.selectedJobId;
  try {
    const [jobRes, pagesRes, eventsRes] = await Promise.all([
      fetch(`${API_BASE}/${jobId}`, { headers: headers() }),
      fetch(`${API_BASE}/${jobId}/pages`, { headers: headers() }),
      fetch(`${API_BASE}/${jobId}/events`, { headers: headers() }),
    ]);

    if (!jobRes.ok) throw new Error(`Job lookup failed (HTTP ${jobRes.status})`);
    const [job, pages, events] = await Promise.all([
      jobRes.json(),
      pagesRes.ok ? pagesRes.json() : [],
      eventsRes.ok ? eventsRes.json() : [],
    ]);

    if (state.selectedJobId !== jobId) return;

    const statusKey = `${job.jobId}:${job.status}:${job.completedPages}:${job.totalPages}:${job.triageOutcome}`;
    if (state.lastStatusKey && state.lastStatusKey !== statusKey) {
      announce(`Job ${job.filename} is now ${job.status} (${job.completedPages} of ${job.totalPages} pages).`);
    }
    state.lastStatusKey = statusKey;

    state.selectedJob = job;
    state.pages = pages;
    state.events = events;

    // Keep sidebar job summary synced
    const idx = state.jobs.findIndex((j) => j.jobId === job.jobId);
    if (idx >= 0) state.jobs[idx] = job;
    else state.jobs.unshift(job);

    renderJobsList();
    renderMonitorVisibility();
    renderJobHeader(job);
    renderProgress(job);
    renderStepper(job, pages, events);
    renderPagesTable(pages);
    renderTimeline(events);
    renderIssues(job);

    if (resetBundleView) {
      state.bundleText = null;
      state.bundleJobId = null;
      resetBundleUi();
    }
    await maybeLoadBundle(job);

    if (!isTerminal(job.status)) {
      schedulePolling();
    } else {
      stopPolling();
    }
  } catch (err) {
    stopPolling();
    showInline(els.jobErrorBanner, err.message || 'Failed to load job status.');
  }
}

function renderJobHeader(job) {
  els.jobFilename.textContent = job.filename;
  els.jobIdDisplay.textContent = job.jobId;
  els.jobUpdatedAt.textContent = `Updated ${formatTime(job.updatedAt)}`;

  els.jobStatusBadge.className = `badge ${badgeClass(job.status)}`;
  els.jobStatusBadge.textContent = job.status;

  if (job.triageOutcome) {
    els.jobTriageBadge.className = `badge ${badgeClass(job.triageOutcome)}`;
    els.jobTriageBadge.textContent = job.triageOutcome;
    els.jobTriageBadge.hidden = false;
  } else {
    els.jobTriageBadge.hidden = true;
  }

  const hasResumable = state.pages.some((p) => p.status === 'FAILED' || p.status === 'PENDING');
  const canRetry = job.status === 'FAILED' || (job.status !== 'PROCESSING' && hasResumable);
  els.retryJobBtn.hidden = !canRetry;

  if (job.dlqReason || job.errorMessage) {
    const prefix = job.dlqReason ? 'DLQ: ' : 'Error: ';
    showInline(els.jobErrorBanner, prefix + (job.dlqReason || job.errorMessage));
  } else {
    showInline(els.jobErrorBanner, '');
  }
}

function renderProgress(job) {
  if (job.status === 'PENDING' || (job.status === 'PROCESSING' && job.totalPages === 0)) {
    els.pageProgress.removeAttribute('value');
    els.pageProgress.max = 1;
    els.pageProgressText.textContent = job.status === 'PENDING' ? 'Queued…' : 'Reading PDF…';
  } else {
    const total = Math.max(job.totalPages, 1);
    els.pageProgress.max = total;
    els.pageProgress.value = Math.min(job.completedPages, total);
    const pct = job.totalPages > 0 ? Math.round((job.completedPages / total) * 100) : 0;
    els.pageProgressText.textContent = `${job.completedPages} / ${job.totalPages} pages (${pct}%)`;
  }

  const fillColor =
    job.status === 'FAILED' ? 'var(--danger)' :
    job.status === 'NEEDS_REVIEW' ? 'var(--warn)' :
    job.status === 'COMPLETED' ? 'var(--success)' :
    'var(--accent)';
  els.pageProgress.style.setProperty('--progress-fill', fillColor);

  els.kpiConfidence.textContent = job.confidence != null ? `${Math.round(job.confidence * 100)}%` : '—';
  els.kpiRetries.textContent = String(job.retryCount ?? 0);
  els.kpiWarnings.textContent = String((job.warnings || []).length);
  els.kpiIssues.textContent = String((job.validationIssues || []).length);
}

function setStepState(stage, cssClass, detail) {
  const el = els.stepper.querySelector(`[data-stage="${stage}"]`);
  if (!el) return;
  el.classList.remove('is-done', 'is-active', 'is-warn', 'is-error');
  if (cssClass) el.classList.add(cssClass);
  el.querySelector('.step-detail').textContent = detail;
}

function renderStepper(job, pages, events) {
  const eventTypes = new Set(events.map((e) => e.eventType));

  // 1. Ingested & Encrypted
  const ingested = eventTypes.has('JOB_SUBMITTED') || Boolean(job.jobId);
  setStepState('ingest', ingested ? 'is-done' : 'is-active',
    eventTypes.has('JOB_DUPLICATE_HIT') ? 'SHA-256 cached (deduped)' : 'Stored with AES-256 SSE');

  // 2. Worker Claimed
  if (eventTypes.has('JOB_STARTED') || job.status !== 'PENDING') {
    setStepState('claim', 'is-done', 'Claimed by virtual thread');
  } else {
    setStepState('claim', 'is-active', 'Queued in DB');
  }

  // 3. Vision Extraction
  const failedPages = pages.filter((p) => p.status === 'FAILED').length;
  if (job.totalPages > 0 && job.completedPages === job.totalPages && failedPages === 0) {
    setStepState('pages', 'is-done', `${job.completedPages}/${job.totalPages} pages extracted`);
  } else if (failedPages > 0 || (job.status === 'FAILED' && job.totalPages === 0)) {
    setStepState('pages', 'is-error',
      job.totalPages === 0 ? 'PDF unreadable (poison-pill)' : `${failedPages} page(s) failed`);
  } else if (job.status === 'PROCESSING') {
    setStepState('pages', 'is-active',
      job.totalPages > 0 ? `${job.completedPages}/${job.totalPages} completed…` : 'Rendering PNG pages…');
  } else {
    setStepState('pages', '', 'Waiting…');
  }

  // 4. Merge & FHIR Validate
  const hasValidationResult = eventTypes.has('JOB_COMPLETED') || eventTypes.has('JOB_NEEDS_REVIEW');
  if (hasValidationResult) {
    const issueCount = (job.validationIssues || []).length;
    setStepState('validate', issueCount > 0 ? 'is-warn' : 'is-done',
      issueCount > 0 ? `${issueCount} FHIR issue(s)` : 'Valid HL7 FHIR R4');
  } else if (job.totalPages > 0 && job.completedPages === job.totalPages && job.status === 'PROCESSING') {
    setStepState('validate', 'is-active', 'Validating Bundle…');
  } else {
    setStepState('validate', '', 'Waiting…');
  }

  // 5. Triage Outcome
  if (job.triageOutcome === 'AUTO_APPROVED') {
    setStepState('triage', 'is-done', 'AUTO_APPROVED');
  } else if (job.triageOutcome === 'NEEDS_REVIEW') {
    setStepState('triage', 'is-warn', 'NEEDS_REVIEW');
  } else if (job.triageOutcome === 'FAILED_DLQ') {
    setStepState('triage', 'is-error', 'FAILED_DLQ');
  } else if (job.status === 'FAILED') {
    setStepState('triage', 'is-error', 'FAILED (retryable)');
  } else {
    setStepState('triage', '', 'Pending…');
  }
}

function renderPagesTable(pages) {
  els.pagesTbody.textContent = '';
  if (pages.length === 0) {
    const tr = document.createElement('tr');
    const td = document.createElement('td');
    td.colSpan = 7;
    td.className = 'empty-muted';
    td.textContent = 'No page records yet.';
    tr.append(td);
    els.pagesTbody.append(tr);
    return;
  }

  for (const p of pages) {
    const tr = document.createElement('tr');

    const th = document.createElement('th');
    th.scope = 'row';
    th.textContent = `Page ${p.pageNumber}`;

    const statusTd = document.createElement('td');
    const badge = document.createElement('span');
    badge.className = `badge ${badgeClass(p.status)}`;
    badge.textContent = p.dlqFlag ? `${p.status} · DLQ` : p.status;
    statusTd.append(badge);

    const confTd = document.createElement('td');
    confTd.textContent = p.confidence != null ? `${Math.round(p.confidence * 100)}%` : '—';

    const latTd = document.createElement('td');
    latTd.textContent = p.latencyMs != null ? `${p.latencyMs} ms` : '—';

    const retryTd = document.createElement('td');
    retryTd.textContent = String(p.retryCount ?? 0);

    const blobTd = document.createElement('td');
    blobTd.textContent = p.hasRenderedImage ? 'Stored (AES-256)' : '—';

    const noteTd = document.createElement('td');
    noteTd.textContent = p.errorMessage || '—';

    tr.append(th, statusTd, confTd, latTd, retryTd, blobTd, noteTd);
    els.pagesTbody.append(tr);
  }
}

function renderTimeline(events) {
  els.eventsTimeline.textContent = '';
  if (events.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = 'No audit events recorded yet.';
    els.eventsTimeline.append(li);
    return;
  }

  for (const ev of events) {
    const li = document.createElement('li');
    const tone =
      ev.eventType.includes('FAILED') || ev.eventType.includes('DLQ') ? 'is-error' :
      ev.eventType.includes('COMPLETED') ? 'is-ok' :
      ev.eventType.includes('REVIEW') ? 'is-warn' :
      'is-info';
    li.className = `timeline-item ${tone}`;

    const head = document.createElement('div');
    head.className = 'timeline-head';

    const type = document.createElement('strong');
    type.textContent = ev.eventType;
    head.append(type);

    if (ev.pageNumber != null) {
      const pg = document.createElement('span');
      pg.className = 'badge badge-neutral';
      pg.textContent = `Page ${ev.pageNumber}`;
      head.append(pg);
    }

    const time = document.createElement('span');
    time.className = 'timeline-time';
    time.textContent = formatTime(ev.createdAt);
    head.append(time);

    li.append(head);

    if (ev.details && Object.keys(ev.details).length > 0) {
      const pre = document.createElement('p');
      pre.className = 'timeline-details';
      pre.textContent = JSON.stringify(ev.details);
      li.append(pre);
    }

    els.eventsTimeline.append(li);
  }
}

function renderIssues(job) {
  els.warningsList.textContent = '';
  const warnings = job.warnings || [];
  if (warnings.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = 'No extraction warnings.';
    els.warningsList.append(li);
  } else {
    for (const w of warnings) {
      const li = document.createElement('li');
      li.textContent = w;
      els.warningsList.append(li);
    }
  }

  els.validationIssuesList.textContent = '';
  const issues = job.validationIssues || [];
  if (issues.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = 'No FHIR validation issues.';
    els.validationIssuesList.append(li);
  } else {
    for (const iss of issues) {
      const li = document.createElement('li');
      li.textContent = iss;
      els.validationIssuesList.append(li);
    }
  }
}

function resetBundleUi() {
  els.bundleSummary.textContent = '';
  els.bundleCode.textContent = '';
  els.bundleViewer.hidden = true;
  els.copyBundleBtn.hidden = true;
  els.downloadBundleBtn.hidden = true;
  els.bundleEmptyMsg.hidden = false;
  els.bundleEmptyMsg.textContent = 'No validated FHIR R4 bundle is available yet.';
}

async function maybeLoadBundle(job) {
  if (state.bundleJobId === job.jobId && state.bundleText) return;
  if (job.status !== 'COMPLETED' && job.status !== 'NEEDS_REVIEW') {
    resetBundleUi();
    return;
  }

  try {
    const res = await fetch(`${API_BASE}/${job.jobId}/bundle`, { headers: headers() });
    if (!res.ok) {
      resetBundleUi();
      if (res.status === 409) {
        els.bundleEmptyMsg.textContent = 'Bundle did not pass FHIR validation; inspect Issues & Warnings.';
      }
      return;
    }
    const text = await res.text();
    state.bundleText = text;
    state.bundleJobId = job.jobId;

    els.bundleCode.textContent = text;
    els.bundleViewer.hidden = false;
    els.bundleEmptyMsg.hidden = true;
    els.copyBundleBtn.hidden = false;
    els.downloadBundleBtn.hidden = false;

    els.bundleSummary.textContent = '';
    try {
      const parsed = JSON.parse(text);
      const counts = {};
      for (const entry of parsed.entry || []) {
        const rt = entry?.resource?.resourceType;
        if (rt) counts[rt] = (counts[rt] || 0) + 1;
      }
      for (const [rt, count] of Object.entries(counts)) {
        const chip = document.createElement('span');
        chip.className = 'badge badge-neutral';
        chip.textContent = `${rt}: ${count}`;
        els.bundleSummary.append(chip);
      }
    } catch { /* ignore summary parse failure */ }
  } catch {
    resetBundleUi();
  }
}

saveTenant(state.tenantId);
loadJobs();
