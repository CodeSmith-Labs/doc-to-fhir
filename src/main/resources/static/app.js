const API_BASE = '/api/v1/extractions';
const POLL_ACTIVE_MS = 2000;
const POLL_IDLE_MS = 10000;
const TENANT_KEY = 'doc-to-fhir.tenant';

const STATUS_LABELS = {
  PENDING: 'Queued',
  PROCESSING: 'Processing',
  NEEDS_REVIEW: 'Needs Review',
  COMPLETED: 'Completed',
  AUTO_APPROVED: 'Auto-Approved',
  HUMAN_APPROVED: 'Approved',
  REJECTED: 'Rejected',
  FAILED: 'Failed',
  FAILED_DLQ: 'Action Needed',
};

const EVENT_LABELS = {
  JOB_SUBMITTED: 'Document uploaded',
  JOB_DUPLICATE_HIT: 'Duplicate document detected',
  JOB_STARTED: 'Processing started',
  PAGE_COMPLETED: 'Page extracted',
  PAGE_FAILED: 'Page extraction failed',
  PAGE_DLQ: 'Page moved to attention queue',
  JOB_COMPLETED: 'Validated & auto-approved',
  JOB_NEEDS_REVIEW: 'Flagged for clinical review',
  REVIEW_APPROVED: 'Approved by reviewer',
  REVIEW_REJECTED: 'Rejected by reviewer',
  JOB_FAILED: 'Processing failed',
  JOB_DLQ: 'Document could not be processed',
  JOB_RETRY_REQUESTED: 'Retry requested',
  JOB_LEASE_RECOVERED: 'Recovered after interruption',
  DELIVERY_SUCCEEDED: 'Delivered to destination',
  DELIVERY_FAILED: 'Delivery failed',
};

const CATEGORY_LABELS = {
  'vital-signs': 'Vitals',
  laboratory: 'Labs',
  imaging: 'Imaging',
  procedure: 'Procedures',
  exam: 'Physical Exam',
};

const state = {
  tenantId: loadTenant(),
  jobs: [],
  selectedJobId: null,
  selectedJob: null,
  pages: [],
  events: [],
  bundleText: null,
  bundleParsed: null,
  bundleJobId: null,
  obsCategory: 'all',
  pollTimer: null,
  pollInFlight: false,
  sseController: null,
  sseConnected: false,
  sseReconnectTimer: null,
  sseRetryMs: 2000,
  sseDebounceTimer: null,
  selectedFile: null,
  lastStatusKey: '',
  queueFilter: 'all',
  previewObjectUrl: null,
  renderedCorrectionJobId: null,
  reviewSourceUrl: null,
  reviewSourceJobId: null,
  reviewSourcePage: 1,
  reviewSourceVisible: true,
};

const els = {
  liveStatus: document.getElementById('live-status'),
  toastRegion: document.getElementById('toast-region'),
  toggleUploadBtn: document.getElementById('toggle-upload-btn'),
  uploadDrawer: document.getElementById('upload-drawer'),
  tenantForm: document.getElementById('tenant-form'),
  tenantInput: document.getElementById('tenant-input'),
  uploadTenantName: document.getElementById('upload-tenant-name'),
  statTotal: document.getElementById('stat-total'),
  statReview: document.getElementById('stat-review'),
  statApproved: document.getElementById('stat-approved'),
  statActive: document.getElementById('stat-active'),
  refreshJobsBtn: document.getElementById('refresh-jobs-btn'),
  jobFilterInput: document.getElementById('job-filter-input'),
  filterAllBtn: document.getElementById('filter-all-btn'),
  filterReviewBtn: document.getElementById('filter-review-btn'),
  filterApprovedBtn: document.getElementById('filter-approved-btn'),
  reviewQueueCount: document.getElementById('review-queue-count'),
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
  jobIdCopyBtn: document.getElementById('job-id-copy-btn'),
  jobIdShort: document.getElementById('job-id-short'),
  jobUpdatedAt: document.getElementById('job-updated-at'),
  autoPollToggle: document.getElementById('auto-poll-toggle'),
  refreshJobBtn: document.getElementById('refresh-job-btn'),
  retryJobBtn: document.getElementById('retry-job-btn'),
  pageProgress: document.getElementById('page-progress'),
  pageProgressText: document.getElementById('page-progress-text'),
  kpiConfidence: document.getElementById('kpi-confidence'),
  kpiPages: document.getElementById('kpi-pages'),
  kpiIssues: document.getElementById('kpi-issues'),
  kpiRetries: document.getElementById('kpi-retries'),
  stepper: document.getElementById('pipeline-stepper'),
  jobErrorBanner: document.getElementById('job-error-banner'),
  reviewPanel: document.getElementById('review-panel'),
  reviewWorkspace: document.getElementById('review-workspace'),
  toggleReviewSourceBtn: document.getElementById('toggle-review-source-btn'),
  reviewSourcePane: document.getElementById('review-source-pane'),
  reviewSourceLabel: document.getElementById('review-source-label'),
  reviewPrevPageBtn: document.getElementById('review-prev-page-btn'),
  reviewNextPageBtn: document.getElementById('review-next-page-btn'),
  reviewPageIndicator: document.getElementById('review-page-indicator'),
  reviewOpenFullLink: document.getElementById('review-open-full-link'),
  reviewPageChips: document.getElementById('review-page-chips'),
  reviewSourceStatus: document.getElementById('review-source-status'),
  reviewSourceImg: document.getElementById('review-source-img'),
  reviewSummaryText: document.getElementById('review-summary-text'),
  reviewCorrectionsContainer: document.getElementById('review-corrections-container'),
  reviewNoteInput: document.getElementById('review-note-input'),
  reviewApproveBtn: document.getElementById('review-approve-btn'),
  reviewRejectBtn: document.getElementById('review-reject-btn'),
  reviewRescanBtn: document.getElementById('review-rescan-btn'),
  reviewFeedback: document.getElementById('review-feedback'),
  tabIssuesBadge: document.getElementById('tab-issues-badge'),
  summaryEmptyMsg: document.getElementById('summary-empty-msg'),
  clinicalSummaryContent: document.getElementById('clinical-summary-content'),
  patientBanner: document.getElementById('patient-banner'),
  summaryCounts: document.getElementById('summary-counts'),
  conditionsBlock: document.getElementById('conditions-block'),
  conditionsGrid: document.getElementById('conditions-grid'),
  medicationsBlock: document.getElementById('medications-block'),
  medicationsGrid: document.getElementById('medications-grid'),
  observationsBlock: document.getElementById('observations-block'),
  obsCategoryFilters: document.getElementById('obs-category-filters'),
  observationsTbody: document.getElementById('observations-tbody'),
  provenanceDetails: document.getElementById('provenance-details'),
  provenanceBody: document.getElementById('provenance-body'),
  pagesLayout: document.getElementById('pages-layout'),
  pagesTbody: document.getElementById('pages-tbody'),
  pageImagePreview: document.getElementById('page-image-preview'),
  pagePreviewCaption: document.getElementById('page-preview-caption'),
  pagePreviewImg: document.getElementById('page-preview-img'),
  openPagePreviewLink: document.getElementById('open-page-preview-link'),
  closePagePreviewBtn: document.getElementById('close-page-preview-btn'),
  eventsTimeline: document.getElementById('events-timeline'),
  warningsSection: document.getElementById('warnings-section'),
  warningsList: document.getElementById('warnings-list'),
  validationIssuesList: document.getElementById('validation-issues-list'),
  bundleSummary: document.getElementById('bundle-summary'),
  copyBundleBtn: document.getElementById('copy-bundle-btn'),
  downloadBundleBtn: document.getElementById('download-bundle-btn'),
  bundleEmptyMsg: document.getElementById('bundle-empty-msg'),
  bundleViewer: document.getElementById('bundle-viewer'),
  bundleCode: document.getElementById('bundle-code'),
};

const tabs = [...document.querySelectorAll('[role="tab"]')];
const panels = [...document.querySelectorAll('[role="tabpanel"]')];

function loadTenant() {
  try {
    const saved = localStorage.getItem(TENANT_KEY);
    if (saved && /^[A-Za-z0-9._-]{1,64}$/.test(saved)) return saved;
  } catch { /* ignore */ }
  return 'default';
}

function saveTenant(tenant) {
  state.tenantId = tenant;
  try { localStorage.setItem(TENANT_KEY, tenant); } catch { /* ignore */ }
  els.tenantInput.value = tenant;
  els.uploadTenantName.textContent = tenant;
}

function headers() {
  return { 'X-Tenant-Id': state.tenantId };
}

function humanLabel(code) {
  if (!code) return '—';
  return STATUS_LABELS[code] || code.replace(/_/g, ' ').toLowerCase().replace(/\b\w/g, (c) => c.toUpperCase());
}

function eventLabel(code) {
  return EVENT_LABELS[code] || humanLabel(code);
}

function titleCase(str) {
  if (!str) return '';
  return str.replace(/_/g, ' ').toLowerCase().replace(/\b\w/g, (c) => c.toUpperCase());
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
    month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit',
  });
}

function formatDuration(ms) {
  if (ms == null || !Number.isFinite(ms)) return '—';
  if (ms < 1000) return `${ms} ms`;
  return `${(ms / 1000).toFixed(1)} s`;
}

function badgeClass(status) {
  switch (status) {
    case 'COMPLETED':
    case 'AUTO_APPROVED':
    case 'HUMAN_APPROVED':
      return 'badge-completed';
    case 'NEEDS_REVIEW':
      return 'badge-review';
    case 'FAILED':
    case 'REJECTED':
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
  return status === 'COMPLETED' || status === 'NEEDS_REVIEW' || status === 'REJECTED' || status === 'FAILED';
}

function announce(msg) {
  if (typeof document.ariaNotify === 'function') {
    try { document.ariaNotify(msg); return; } catch { /* fallback */ }
  }
  els.liveStatus.textContent = '';
  requestAnimationFrame(() => { els.liveStatus.textContent = msg; });
}

function showToast(message, tone = 'info') {
  const toast = document.createElement('div');
  toast.className = `toast is-${tone}`;
  toast.setAttribute('popover', 'manual');

  const span = document.createElement('span');
  span.textContent = message;

  const closeBtn = document.createElement('button');
  closeBtn.type = 'button';
  closeBtn.className = 'toast-close';
  closeBtn.setAttribute('aria-label', 'Dismiss notification');
  closeBtn.textContent = '×';

  let timerId = null;
  const dismiss = () => {
    if (timerId) clearTimeout(timerId);
    try { toast.hidePopover?.(); } catch { /* ignore */ }
    setTimeout(() => toast.remove(), 220);
  };
  closeBtn.addEventListener('click', dismiss);

  toast.append(span, closeBtn);
  els.toastRegion.append(toast);
  try {
    toast.showPopover?.();
  } catch {
    toast.classList.add(':popover-open');
  }
  announce(message);

  // Pause auto-dismiss while keyboard focus is inside the toast
  const schedule = () => {
    timerId = setTimeout(() => {
      if (toast.contains(document.activeElement)) {
        schedule();
      } else {
        dismiss();
      }
    }, 4500);
  };
  schedule();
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
  if ((selectedTab.id === 'tab-bundle' || selectedTab.id === 'tab-summary') && state.selectedJob) {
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

els.toggleUploadBtn.addEventListener('click', () => {
  els.uploadDrawer.open = true;
  els.uploadDrawer.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  els.fileInput.focus({ preventScroll: true });
});

els.tenantForm.addEventListener('submit', async (e) => {
  e.preventDefault();
  const raw = els.tenantInput.value.trim();
  if (!/^[A-Za-z0-9._-]{1,64}$/.test(raw)) {
    els.tenantInput.setAttribute('aria-invalid', 'true');
    showToast('Invalid workspace name. Use letters, numbers, dot, underscore, or hyphen.', 'error');
    return;
  }
  els.tenantInput.removeAttribute('aria-invalid');
  saveTenant(raw);
  disconnectEventStream();
  stopPolling();
  closePagePreview();
  clearReviewSource();
  state.selectedJobId = null;
  state.selectedJob = null;
  state.bundleText = null;
  state.bundleParsed = null;
  state.bundleJobId = null;
  renderMonitorVisibility();
  await loadJobs();
  if (els.autoPollToggle.checked && !document.hidden) {
    connectEventStream();
  }
  showToast(`Switched to workspace "${raw}"`, 'info');
});

els.tenantInput.addEventListener('input', () => els.tenantInput.removeAttribute('aria-invalid'));

els.fileInput.addEventListener('change', () => {
  setSelectedFile(els.fileInput.files?.[0] ?? null);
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
    showInline(els.uploadError, 'Please select a PDF document to upload.');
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
      showToast('This document was already uploaded — opened existing record.', 'info');
    } else {
      showToast('Document uploaded and queued for processing.', 'success');
    }

    setSelectedFile(null);
    els.uploadDrawer.open = false;
    state.selectedJobId = payload.jobId;
    state.bundleText = null;
    state.bundleParsed = null;
    state.bundleJobId = null;
    await Promise.all([loadJobs(), refreshSelectedJob(true)]);
    els.monitorHeading.focus();
  } catch (err) {
    showInline(els.uploadError, err.message || 'Upload failed.');
    showToast(err.message || 'Upload failed.', 'error');
  } finally {
    els.uploadSubmitBtn.disabled = false;
    els.uploadBtnLabel.textContent = 'Process Document';
  }
});

els.jobIdCopyBtn.addEventListener('click', async () => {
  if (!state.selectedJobId) return;
  try {
    await navigator.clipboard.writeText(state.selectedJobId);
    showToast('Reference ID copied.', 'info');
  } catch {
    showToast('Could not copy reference ID.', 'error');
  }
});

els.refreshJobsBtn.addEventListener('click', () => loadJobs());
els.jobFilterInput.addEventListener('input', () => renderJobsList());

function setQueueFilter(filter) {
  state.queueFilter = filter;
  const mapping = {
    all: els.filterAllBtn,
    review: els.filterReviewBtn,
    approved: els.filterApprovedBtn,
  };
  Object.entries(mapping).forEach(([key, btn]) => {
    const active = key === filter;
    btn.classList.toggle('is-active', active);
    btn.setAttribute('aria-pressed', String(active));
  });
  renderJobsList();
}

els.filterAllBtn.addEventListener('click', () => setQueueFilter('all'));
els.filterReviewBtn.addEventListener('click', () => setQueueFilter('review'));
els.filterApprovedBtn.addEventListener('click', () => setQueueFilter('approved'));

els.closePagePreviewBtn.addEventListener('click', () => closePagePreview());
els.reviewApproveBtn.addEventListener('click', () => submitReview('APPROVE'));
els.reviewRejectBtn.addEventListener('click', () => submitReview('REJECT'));
els.reviewRescanBtn.addEventListener('click', () => els.retryJobBtn.click());
els.toggleReviewSourceBtn.addEventListener('click', () => {
  state.reviewSourceVisible = !state.reviewSourceVisible;
  els.reviewSourcePane.hidden = !state.reviewSourceVisible;
  els.reviewWorkspace.classList.toggle('source-hidden', !state.reviewSourceVisible);
  els.toggleReviewSourceBtn.textContent = state.reviewSourceVisible ? 'Hide Source' : 'Show Source';
});
els.reviewPrevPageBtn.addEventListener('click', () => {
  const pages = getReviewAvailablePages();
  if (state.reviewSourcePage > 1 && state.selectedJobId && pages[state.reviewSourcePage - 2]) {
    loadReviewSourcePage(state.selectedJobId, pages[state.reviewSourcePage - 2].pageNumber);
  }
});
els.reviewNextPageBtn.addEventListener('click', () => {
  const maxPage = getReviewAvailablePages().length;
  if (state.reviewSourcePage < maxPage && state.selectedJobId) {
    const pages = getReviewAvailablePages();
    loadReviewSourcePage(state.selectedJobId, pages[state.reviewSourcePage].pageNumber);
  }
});
els.refreshJobBtn.addEventListener('click', () => refreshSelectedJob(false));

els.autoPollToggle.addEventListener('change', () => {
  if (els.autoPollToggle.checked) {
    connectEventStream();
    schedulePolling(0);
  } else {
    disconnectEventStream();
    stopPolling();
  }
});

document.addEventListener('visibilitychange', () => {
  if (!document.hidden && els.autoPollToggle.checked) {
    if (!state.sseConnected) connectEventStream();
    refreshNowAndReschedule();
  }
});

window.addEventListener('focus', () => {
  if (!document.hidden && els.autoPollToggle.checked) {
    if (!state.sseConnected) connectEventStream();
    refreshNowAndReschedule();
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
    if (!res.ok) throw new Error(payload.error || `Retry failed (HTTP ${res.status})`);
    showInline(els.jobErrorBanner, '');
    showToast('Retry started for incomplete pages.', 'info');
    await Promise.all([loadJobs(), refreshSelectedJob(false)]);
  } catch (err) {
    showInline(els.jobErrorBanner, err.message || 'Could not retry document.');
  } finally {
    els.retryJobBtn.disabled = false;
  }
});

els.copyBundleBtn.addEventListener('click', async () => {
  if (!state.bundleText) return;
  try {
    await navigator.clipboard.writeText(state.bundleText);
    showToast('FHIR R4 JSON copied to clipboard.', 'success');
  } catch {
    showToast('Clipboard copy failed.', 'error');
  }
});

els.downloadBundleBtn.addEventListener('click', () => {
  if (!state.bundleText || !state.selectedJob) return;
  const blob = new Blob([state.bundleText], { type: 'application/fhir+json' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  const baseName = state.selectedJob.filename.replace(/\.pdf$/i, '') || 'bundle';
  a.href = url;
  a.download = `${baseName}-fhir-r4.json`;
  document.body.append(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
});

function getReviewAvailablePages() {
  return (state.pages || []).filter((p) => p.hasRenderedImage);
}

function clearReviewSource() {
  if (state.reviewSourceUrl) {
    URL.revokeObjectURL(state.reviewSourceUrl);
    state.reviewSourceUrl = null;
  }
  state.reviewSourceJobId = null;
  els.reviewSourceImg.removeAttribute('src');
  els.reviewSourceImg.hidden = true;
  els.reviewOpenFullLink.removeAttribute('href');
  els.reviewPageChips.textContent = '';
  els.reviewPageIndicator.textContent = '—';
}

function renderReviewPageControls(activePageNumber) {
  const avail = getReviewAvailablePages();
  const idx = avail.findIndex((p) => p.pageNumber === activePageNumber);
  els.reviewPageIndicator.textContent = avail.length > 0 ? `Page ${activePageNumber} of ${avail.length}` : '—';
  els.reviewPrevPageBtn.disabled = idx <= 0;
  els.reviewNextPageBtn.disabled = idx < 0 || idx >= avail.length - 1;
  els.reviewPageChips.textContent = '';
  if (avail.length > 1) {
    for (const p of avail) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = `filter-chip ${p.pageNumber === activePageNumber ? 'is-active' : ''}`;
      btn.textContent = `P${p.pageNumber}`;
      btn.addEventListener('click', () => loadReviewSourcePage(state.selectedJobId, p.pageNumber));
      els.reviewPageChips.append(btn);
    }
  }
}

async function loadReviewSourcePage(jobId, pageNumber) {
  const avail = getReviewAvailablePages();
  if (avail.length === 0) {
    clearReviewSource();
    els.reviewSourceStatus.textContent = 'No source page images are available for this document.';
    els.reviewSourceStatus.hidden = false;
    return;
  }
  const targetPage = avail.some((p) => p.pageNumber === pageNumber) ? pageNumber : avail[0].pageNumber;
  state.reviewSourcePage = avail.findIndex((p) => p.pageNumber === targetPage) + 1;
  state.reviewSourceJobId = jobId;
  els.reviewSourceLabel.textContent = `Original Document · Page ${targetPage}`;
  renderReviewPageControls(targetPage);
  els.reviewSourceStatus.textContent = `Loading page ${targetPage}…`;
  els.reviewSourceStatus.hidden = false;
  els.reviewSourceImg.hidden = true;

  try {
    const res = await fetch(`${API_BASE}/${jobId}/pages/${targetPage}/image`, { headers: headers() });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const blob = await res.blob();
    if (state.selectedJobId !== jobId) return;
    if (state.reviewSourceUrl) URL.revokeObjectURL(state.reviewSourceUrl);
    state.reviewSourceUrl = URL.createObjectURL(blob);
    els.reviewSourceImg.src = state.reviewSourceUrl;
    els.reviewSourceImg.hidden = false;
    els.reviewSourceStatus.hidden = true;
    els.reviewOpenFullLink.href = state.reviewSourceUrl;
  } catch (err) {
    els.reviewSourceStatus.textContent = `Could not load page ${targetPage}.`;
    els.reviewSourceStatus.hidden = false;
  }
}

function closePagePreview() {
  if (state.previewObjectUrl) {
    URL.revokeObjectURL(state.previewObjectUrl);
    state.previewObjectUrl = null;
  }
  els.pagePreviewImg.removeAttribute('src');
  els.openPagePreviewLink.removeAttribute('href');
  els.pageImagePreview.hidden = true;
  els.pagesLayout.classList.remove('has-preview');
}

async function openPagePreview(jobId, pageNumber) {
  closePagePreview();
  try {
    const res = await fetch(`${API_BASE}/${jobId}/pages/${pageNumber}/image`, { headers: headers() });
    if (!res.ok) throw new Error(`Could not load page image (HTTP ${res.status})`);
    const blob = await res.blob();
    state.previewObjectUrl = URL.createObjectURL(blob);
    els.pagePreviewCaption.textContent = `Source Document · Page ${pageNumber}`;
    els.pagePreviewImg.src = state.previewObjectUrl;
    els.openPagePreviewLink.href = state.previewObjectUrl;
    els.pageImagePreview.hidden = false;
    els.pagesLayout.classList.add('has-preview');
  } catch (err) {
    showToast(err.message || 'Could not load source page.', 'error');
  }
}

function collectReviewCorrections() {
  const inputs = [...els.reviewCorrectionsContainer.querySelectorAll('[data-fix-kind]')];
  let patientMrn = null;
  let patientDob = null;
  const obsMap = new Map();

  for (const input of inputs) {
    const val = input.value.trim();
    if (!val) continue;
    const kind = input.dataset.fixKind;
    if (kind === 'patient-mrn') patientMrn = val;
    else if (kind === 'patient-dob') patientDob = val;
    else if (kind === 'obs-date' || kind === 'obs-code' || kind === 'obs-value') {
      const obsId = input.dataset.obsId || '';
      const testName = input.dataset.testName || '';
      const key = obsId || testName;
      if (!obsMap.has(key)) {
        obsMap.set(key, {
          observationId: obsId || null,
          testName: testName || null,
          effectiveDate: null,
          code: null,
          value: null,
        });
      }
      const entry = obsMap.get(key);
      if (kind === 'obs-date') entry.effectiveDate = val;
      if (kind === 'obs-code') entry.code = val;
      if (kind === 'obs-value') entry.value = val;
    }
  }

  const observations = [...obsMap.values()];
  if (!patientMrn && !patientDob && observations.length === 0) return null;
  return { patientMrn, patientDob, observations };
}

function renderCorrectionFields(job, bundle) {
  // Don't wipe user typing during auto-refresh for the same job
  if (state.renderedCorrectionJobId === job.jobId) return;
  els.reviewCorrectionsContainer.textContent = '';

  const issues = job.validationIssues || [];
  const resources = (bundle?.entry || []).map((e) => e.resource).filter(Boolean);
  const observations = resources.filter((r) => r.resourceType === 'Observation');
  const fields = [];

  const needsMrn = issues.some((i) => i.includes('MISSING_MRN'));
  const needsDob = issues.some((i) => i.includes('MISSING_DOB') || i.includes('INVALID_DOB_FORMAT'));

  if (needsMrn) {
    fields.push(buildCorrectionField({
      label: 'Medical Record Number (MRN)',
      hint: 'Missing on the document — enter from the patient chart.',
      type: 'text',
      placeholder: 'e.g. MRN-849201',
      attrs: { 'data-fix-kind': 'patient-mrn' },
    }));
  }

  if (needsDob) {
    fields.push(buildCorrectionField({
      label: 'Patient Date of Birth',
      hint: 'Needed to verify the right patient.',
      type: 'date',
      attrs: { 'data-fix-kind': 'patient-dob' },
    }));
  }

  // Fallback dates: show all observations whose note says defaulted to document_date
  const fallbackObs = observations.filter((o) =>
    (o.note || []).some((n) => (n.text || '').includes('defaulted to document_date')));
  for (const o of fallbackObs) {
    const labelName = humanizeObsName(o.code?.text || 'Test result');
    fields.push(buildCorrectionField({
      label: `Date for "${labelName}"`,
      hint: 'Not printed next to this result — confirm the date it was taken.',
      type: 'date',
      value: o.effectiveDateTime ? o.effectiveDateTime.slice(0, 10) : '',
      attrs: {
        'data-fix-kind': 'obs-date',
        'data-obs-id': o.id || '',
        'data-test-name': o.code?.text || '',
      },
    }));
  }

  // Uncoded lab/quantitative observations: allow entering optional code or fixing value
  const uncodedObs = observations.filter((o) => {
    const name = (o.code?.text || '').toLowerCase();
    return issues.some((i) => i.includes('UNCODED_OBSERVATION') && i.toLowerCase().includes(`'${name}'`));
  });
  for (const o of uncodedObs) {
    const labelName = humanizeObsName(o.code?.text || 'Result');
    fields.push(buildCorrectionField({
      label: `Code for "${labelName}" (optional)`,
      hint: 'Leave blank if this is just a written note or comment.',
      type: 'text',
      placeholder: 'Optional standard code',
      attrs: {
        'data-fix-kind': 'obs-code',
        'data-obs-id': o.id || '',
        'data-test-name': o.code?.text || '',
      },
    }));
  }

  if (fields.length > 0) {
    fields.forEach((f) => els.reviewCorrectionsContainer.append(f));
    els.reviewCorrectionsContainer.hidden = false;
    els.reviewApproveBtn.textContent = 'Save Fixes & Approve';
  } else {
    els.reviewCorrectionsContainer.hidden = true;
    els.reviewApproveBtn.textContent = 'Approve & Finish';
  }
  state.renderedCorrectionJobId = job.jobId;
}

function buildCorrectionField({ label, hint, type, placeholder, value, attrs }) {
  const wrap = document.createElement('div');
  wrap.className = 'correction-field';
  const id = `fix-${Math.random().toString(36).slice(2, 9)}`;

  const lbl = document.createElement('label');
  lbl.htmlFor = id;
  lbl.textContent = label;

  const input = document.createElement('input');
  input.id = id;
  input.type = type || 'text';
  if (placeholder) input.placeholder = placeholder;
  if (value) input.value = value;
  Object.entries(attrs || {}).forEach(([k, v]) => input.setAttribute(k, v));

  wrap.append(lbl, input);
  if (hint) {
    const h = document.createElement('span');
    h.className = 'correction-hint';
    h.textContent = hint;
    wrap.append(h);
  }
  return wrap;
}

async function submitReview(action) {
  if (!state.selectedJobId) return;
  const note = els.reviewNoteInput.value.trim();
  const corrections = action === 'APPROVE' ? collectReviewCorrections() : null;

  if (action === 'REJECT' && !note) {
    els.reviewFeedback.className = 'inline-alert alert-error';
    showInline(els.reviewFeedback, 'Please describe what is wrong or what needs to be fixed before holding this document.');
    els.reviewNoteInput.focus();
    return;
  }

  els.reviewApproveBtn.disabled = true;
  els.reviewRejectBtn.disabled = true;
  showInline(els.reviewFeedback, '');

  try {
    const res = await fetch(`${API_BASE}/${state.selectedJobId}/review`, {
      method: 'POST',
      headers: { ...headers(), 'Content-Type': 'application/json' },
      body: JSON.stringify({ action, note: note || null, corrections }),
    });
    const payload = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(payload.error || `Could not save review (HTTP ${res.status})`);
    els.reviewNoteInput.value = '';
    state.renderedCorrectionJobId = null;
    state.bundleParsed = null;
    state.bundleJobId = null;
    showToast(
      action === 'APPROVE'
        ? (corrections ? 'Fixes saved and document approved.' : 'Document approved.')
        : 'Document placed on hold with your notes.',
      action === 'APPROVE' ? 'success' : 'warn'
    );
    await Promise.all([loadJobs(), refreshSelectedJob(true)]);
  } catch (err) {
    els.reviewFeedback.className = 'inline-alert alert-error';
    showInline(els.reviewFeedback, err.message || 'Could not save review.');
  } finally {
    els.reviewApproveBtn.disabled = false;
    els.reviewRejectBtn.disabled = false;
  }
}

async function loadJobs(options = {}) {
  const { silent = false, skipSelectedRefresh = false } = options;
  try {
    const res = await fetch(API_BASE, { headers: headers(), cache: 'no-store' });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const latestJobs = await res.json();
    const prevSelected = state.selectedJob;
    state.jobs = latestJobs;
    updateWorkspaceMetrics();
    renderJobsList();
    if (!state.selectedJobId && state.jobs.length > 0) {
      const fromHash = location.hash.replace('#job=', '').trim();
      const matched = fromHash && state.jobs.find((j) => j.jobId === fromHash);
      state.selectedJobId = matched ? matched.jobId : state.jobs[0].jobId;
      els.uploadDrawer.open = false;
      await refreshSelectedJob(false);
    } else if (state.jobs.length === 0) {
      els.uploadDrawer.open = true;
    } else if (silent && !skipSelectedRefresh && state.selectedJobId) {
      const updatedSummary = state.jobs.find((j) => j.jobId === state.selectedJobId);
      const changed = updatedSummary && (!prevSelected
        || updatedSummary.status !== prevSelected.status
        || updatedSummary.triageOutcome !== prevSelected.triageOutcome
        || updatedSummary.completedPages !== prevSelected.completedPages
        || updatedSummary.totalPages !== prevSelected.totalPages
        || updatedSummary.updatedAt !== prevSelected.updatedAt);
      if (changed || (updatedSummary && !isTerminal(updatedSummary.status))) {
        await refreshSelectedJob(Boolean(updatedSummary && updatedSummary.status !== prevSelected?.status && updatedSummary.triageOutcome !== prevSelected?.triageOutcome));
      }
    }
    schedulePolling();
  } catch (err) {
    if (!silent) {
      els.jobsList.textContent = '';
      const li = document.createElement('li');
      li.className = 'empty-muted';
      li.textContent = `Could not load documents (${err.message}).`;
      els.jobsList.append(li);
    }
    schedulePolling();
  }
}

function updateWorkspaceMetrics() {
  const total = state.jobs.length;
  const review = state.jobs.filter((j) => j.status === 'NEEDS_REVIEW').length;
  const approved = state.jobs.filter((j) => j.status === 'COMPLETED').length;
  const active = state.jobs.filter((j) => j.status === 'PENDING' || j.status === 'PROCESSING').length;
  els.statTotal.textContent = String(total);
  els.statReview.textContent = String(review);
  els.statApproved.textContent = String(approved);
  els.statActive.textContent = String(active);
  els.reviewQueueCount.textContent = String(review);
}

function renderJobsList() {
  updateWorkspaceMetrics();
  const filter = els.jobFilterInput.value.trim().toLowerCase();
  const filtered = state.jobs.filter((j) => {
    if (state.queueFilter === 'review' && j.status !== 'NEEDS_REVIEW') return false;
    if (state.queueFilter === 'approved' && j.status !== 'COMPLETED') return false;
    if (!filter) return true;
    return j.filename.toLowerCase().includes(filter)
      || humanLabel(j.status).toLowerCase().includes(filter)
      || humanLabel(j.triageOutcome).toLowerCase().includes(filter);
  });

  els.jobsList.textContent = '';
  if (filtered.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = filter || state.queueFilter !== 'all'
      ? 'No matching documents.'
      : 'No documents in this workspace yet.';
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
    const displayStatus = (job.status === 'COMPLETED' && job.triageOutcome) ? job.triageOutcome : job.status;
    badge.className = `badge ${badgeClass(displayStatus)}`;
    badge.textContent = humanLabel(displayStatus);

    top.append(name, badge);

    const sub = document.createElement('div');
    sub.className = 'job-item-sub';
    const progress = document.createElement('span');
    progress.textContent = job.totalPages > 0
      ? `${job.completedPages} of ${job.totalPages} pages`
      : humanLabel(job.status);
    const time = document.createElement('span');
    time.textContent = formatTime(job.updatedAt);
    sub.append(progress, time);

    btn.append(top, sub);
    btn.addEventListener('click', async () => {
      state.selectedJobId = job.jobId;
      state.bundleText = null;
      state.bundleParsed = null;
      state.bundleJobId = null;
      state.renderedCorrectionJobId = null;
      state.obsCategory = 'all';
      closePagePreview();
      clearReviewSource();
      els.uploadDrawer.open = false;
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

function disconnectEventStream() {
  if (state.sseReconnectTimer) {
    clearTimeout(state.sseReconnectTimer);
    state.sseReconnectTimer = null;
  }
  if (state.sseDebounceTimer) {
    clearTimeout(state.sseDebounceTimer);
    state.sseDebounceTimer = null;
  }
  if (state.sseController) {
    const ctrl = state.sseController;
    state.sseController = null;
    ctrl.abort();
  }
  state.sseConnected = false;
}

function scheduleSseReconnect() {
  if (state.sseReconnectTimer || !els.autoPollToggle.checked || document.hidden) return;
  const delay = state.sseRetryMs;
  state.sseRetryMs = Math.min(state.sseRetryMs * 2, 30000);
  state.sseReconnectTimer = setTimeout(() => {
    state.sseReconnectTimer = null;
    connectEventStream();
  }, delay);
}

function handleSseEvent(eventName, rawData) {
  if (eventName === 'connected') {
    state.sseConnected = true;
    state.sseRetryMs = 2000;
    stopPolling();
    return;
  }
  if (eventName !== 'job-update') return;
  let data = null;
  try {
    data = JSON.parse(rawData);
  } catch {
    data = null;
  }
  if (state.sseDebounceTimer) {
    clearTimeout(state.sseDebounceTimer);
  }
  state.sseDebounceTimer = setTimeout(async () => {
    state.sseDebounceTimer = null;
    if (!els.autoPollToggle.checked || document.hidden) return;
    const targetsSelected = Boolean(data?.jobId && data.jobId === state.selectedJobId);
    await loadJobs({ silent: true, skipSelectedRefresh: targetsSelected });
    if (targetsSelected) {
      const terminalChange = data.eventType === 'JOB_COMPLETED'
        || data.eventType === 'JOB_NEEDS_REVIEW'
        || data.eventType === 'REVIEW_APPROVED'
        || data.eventType === 'REVIEW_REJECTED';
      await refreshSelectedJob(terminalChange);
    }
  }, 150);
}

async function connectEventStream() {
  if (state.sseController || !els.autoPollToggle.checked || document.hidden) return;
  const controller = new AbortController();
  state.sseController = controller;

  try {
    const res = await fetch(`${API_BASE}/stream`, {
      headers: { ...headers(), Accept: 'text/event-stream' },
      cache: 'no-store',
      signal: controller.signal,
    });
    if (!res.ok || !res.body) {
      throw new Error(`SSE HTTP ${res.status}`);
    }

    state.sseConnected = true;
    state.sseRetryMs = 2000;
    stopPolling();

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';

    while (!controller.signal.aborted) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const blocks = buffer.split(/\r?\n\r?\n/);
      buffer = blocks.pop() || '';
      for (const block of blocks) {
        let eventName = 'message';
        const dataLines = [];
        for (const line of block.split(/\r?\n/)) {
          if (line.startsWith('event:')) eventName = line.slice(6).trim();
          else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim());
        }
        if (dataLines.length > 0) {
          handleSseEvent(eventName, dataLines.join('\n'));
        }
      }
    }
  } catch (err) {
    if (controller.signal.aborted) return;
  } finally {
    if (state.sseController === controller) {
      state.sseController = null;
      state.sseConnected = false;
      schedulePolling();
      scheduleSseReconnect();
    }
  }
}

function hasAnyActiveJob() {
  return state.jobs.some((j) => j.status === 'PENDING' || j.status === 'PROCESSING');
}

function schedulePolling(overrideDelayMs) {
  stopPolling();
  if (!els.autoPollToggle.checked || document.hidden) return;
  if (state.sseConnected && overrideDelayMs === undefined) return;
  const delay = overrideDelayMs !== undefined
    ? overrideDelayMs
    : (hasAnyActiveJob() ? POLL_ACTIVE_MS : POLL_IDLE_MS);
  state.pollTimer = setTimeout(() => refreshNowAndReschedule(), delay);
}

async function refreshNowAndReschedule() {
  if (!els.autoPollToggle.checked || document.hidden || state.pollInFlight) return;
  stopPolling();
  state.pollInFlight = true;
  try {
    await loadJobs({ silent: true });
  } finally {
    state.pollInFlight = false;
    schedulePolling();
  }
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
      fetch(`${API_BASE}/${jobId}`, { headers: headers(), cache: 'no-store' }),
      fetch(`${API_BASE}/${jobId}/pages`, { headers: headers(), cache: 'no-store' }),
      fetch(`${API_BASE}/${jobId}/events`, { headers: headers(), cache: 'no-store' }),
    ]);

    if (!jobRes.ok) throw new Error(`Document lookup failed (HTTP ${jobRes.status})`);
    const [job, pages, events] = await Promise.all([
      jobRes.json(),
      pagesRes.ok ? pagesRes.json() : [],
      eventsRes.ok ? eventsRes.json() : [],
    ]);

    if (state.selectedJobId !== jobId) return;

    const statusKey = `${job.jobId}:${job.status}:${job.completedPages}:${job.totalPages}:${job.triageOutcome}:${job.updatedAt}:${events.length}`;
    if (state.lastStatusKey && state.lastStatusKey !== statusKey) {
      announce(`${job.filename} is now ${humanLabel(job.status)}.`);
    }
    state.lastStatusKey = statusKey;

    state.selectedJob = job;
    state.pages = pages;
    state.events = events;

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
      state.bundleParsed = null;
      state.bundleJobId = null;
      resetBundleUi();
    }
    await maybeLoadBundle(job);
    schedulePolling();
  } catch (err) {
    showInline(els.jobErrorBanner, err.message || 'Failed to load document status.');
    schedulePolling();
  }
}

function renderJobHeader(job) {
  els.monitorHeading.textContent = job.filename;
  els.jobIdShort.textContent = `Ref #${job.jobId.slice(0, 8)}`;
  els.jobUpdatedAt.textContent = `Updated ${formatTime(job.updatedAt)}`;

  const showPrimary = job.triageOutcome && (job.status === 'COMPLETED' || job.status === 'NEEDS_REVIEW');
  els.jobStatusBadge.className = `badge ${badgeClass(showPrimary ? job.triageOutcome : job.status)}`;
  els.jobStatusBadge.textContent = humanLabel(showPrimary ? job.triageOutcome : job.status);

  // Only show secondary badge when distinct and meaningful
  if (job.triageOutcome && job.triageOutcome !== job.status && !showPrimary) {
    els.jobTriageBadge.className = `badge ${badgeClass(job.triageOutcome)}`;
    els.jobTriageBadge.textContent = humanLabel(job.triageOutcome);
    els.jobTriageBadge.hidden = false;
  } else {
    els.jobTriageBadge.hidden = true;
  }

  const hasResumable = state.pages.some((p) => p.status === 'FAILED' || p.status === 'PENDING');
  const canRetry = job.status === 'FAILED' || (job.status !== 'PROCESSING' && hasResumable);
  els.retryJobBtn.hidden = !canRetry;
  els.reviewRescanBtn.hidden = !canRetry;

  if (job.status === 'NEEDS_REVIEW') {
    const issueCount = (job.validationIssues || []).length;
    els.reviewSummaryText.textContent =
      `Nothing has been sent yet. Compare against the original page on the right — we found ${issueCount} item(s) to double-check.`;
    els.reviewPanel.hidden = false;
    els.reviewSourcePane.hidden = !state.reviewSourceVisible;
    els.reviewWorkspace.classList.toggle('source-hidden', !state.reviewSourceVisible);
    renderCorrectionFields(job, state.bundleParsed);
    if (state.reviewSourceJobId !== job.jobId) {
      loadReviewSourcePage(job.jobId, 1);
    }
  } else {
    els.reviewPanel.hidden = true;
    clearReviewSource();
    state.renderedCorrectionJobId = null;
    showInline(els.reviewFeedback, '');
  }

  if (job.dlqReason || job.errorMessage) {
    showInline(els.jobErrorBanner, job.dlqReason || job.errorMessage);
  } else {
    showInline(els.jobErrorBanner, '');
  }
}

function renderProgress(job) {
  if (job.status === 'PENDING' || (job.status === 'PROCESSING' && job.totalPages === 0)) {
    els.pageProgress.removeAttribute('value');
    els.pageProgress.max = 1;
    els.pageProgressText.textContent = job.status === 'PENDING' ? 'Queued…' : 'Preparing document…';
  } else {
    const total = Math.max(job.totalPages, 1);
    els.pageProgress.max = total;
    els.pageProgress.value = Math.min(job.completedPages, total);
    const pct = job.totalPages > 0 ? Math.round((job.completedPages / total) * 100) : 0;
    els.pageProgressText.textContent = `${job.completedPages} of ${job.totalPages} pages (${pct}%)`;
  }

  const fillColor =
    job.status === 'FAILED' || job.status === 'REJECTED' ? 'var(--danger)' :
    job.status === 'NEEDS_REVIEW' ? 'var(--warn)' :
    job.status === 'COMPLETED' ? 'var(--success)' :
    'var(--accent)';
  els.pageProgress.style.setProperty('--progress-fill', fillColor);

  els.kpiConfidence.textContent = job.confidence != null ? `${Math.round(job.confidence * 100)}%` : '—';
  els.kpiPages.textContent = `${job.completedPages} / ${job.totalPages}`;
  const totalChecks = (job.validationIssues || []).length + (job.warnings || []).length;
  els.kpiIssues.textContent = String(totalChecks);
  els.kpiRetries.textContent = String(job.retryCount ?? 0);

  if (totalChecks > 0) {
    els.tabIssuesBadge.textContent = String(totalChecks);
    els.tabIssuesBadge.hidden = false;
  } else {
    els.tabIssuesBadge.hidden = true;
  }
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
  const ingested = eventTypes.has('JOB_SUBMITTED') || Boolean(job.jobId);
  setStepState('ingest', ingested ? 'is-done' : 'is-active',
    eventTypes.has('JOB_DUPLICATE_HIT') ? 'Matched existing upload' : 'Encrypted & archived');

  if (eventTypes.has('JOB_STARTED') || job.status !== 'PENDING') {
    setStepState('claim', 'is-done', 'Assigned to pipeline');
  } else {
    setStepState('claim', 'is-active', 'Waiting in queue');
  }

  const failedPages = pages.filter((p) => p.status === 'FAILED').length;
  if (job.totalPages > 0 && job.completedPages === job.totalPages && failedPages === 0) {
    setStepState('pages', 'is-done', `${job.completedPages} of ${job.totalPages} pages read`);
  } else if (failedPages > 0 || (job.status === 'FAILED' && job.totalPages === 0)) {
    setStepState('pages', 'is-error', job.totalPages === 0 ? 'Unreadable PDF' : `${failedPages} page(s) failed`);
  } else if (job.status === 'PROCESSING') {
    setStepState('pages', 'is-active', job.totalPages > 0 ? `${job.completedPages} of ${job.totalPages} read…` : 'Reading pages…');
  } else {
    setStepState('pages', '', 'Waiting…');
  }

  const hasValidation = eventTypes.has('JOB_COMPLETED') || eventTypes.has('JOB_NEEDS_REVIEW');
  if (hasValidation) {
    const issueCount = (job.validationIssues || []).length;
    setStepState('validate', issueCount > 0 ? 'is-warn' : 'is-done',
      issueCount > 0 ? `${issueCount} item(s) flagged` : 'All checks passed');
  } else if (job.totalPages > 0 && job.completedPages === job.totalPages && job.status === 'PROCESSING') {
    setStepState('validate', 'is-active', 'Running quality checks…');
  } else {
    setStepState('validate', '', 'Waiting…');
  }

  if (job.triageOutcome === 'AUTO_APPROVED' || job.triageOutcome === 'HUMAN_APPROVED') {
    setStepState('triage', 'is-done', humanLabel(job.triageOutcome));
  } else if (job.triageOutcome === 'NEEDS_REVIEW') {
    setStepState('triage', 'is-warn', 'Ready for review');
  } else if (job.triageOutcome === 'REJECTED') {
    setStepState('triage', 'is-error', 'Rejected');
  } else if (job.triageOutcome === 'FAILED_DLQ') {
    setStepState('triage', 'is-error', 'Action needed');
  } else if (job.status === 'FAILED') {
    setStepState('triage', 'is-error', 'Retry available');
  } else {
    setStepState('triage', '', 'Pending…');
  }
}

function renderPagesTable(pages) {
  els.pagesTbody.textContent = '';
  if (pages.length === 0) {
    const tr = document.createElement('tr');
    const td = document.createElement('td');
    td.colSpan = 5;
    td.className = 'empty-muted';
    td.textContent = 'No pages processed yet.';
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
    badge.textContent = p.dlqFlag ? 'Attention Needed' : humanLabel(p.status);
    statusTd.append(badge);

    const confTd = document.createElement('td');
    confTd.textContent = p.confidence != null ? `${Math.round(p.confidence * 100)}%` : '—';

    const timeTd = document.createElement('td');
    timeTd.textContent = formatDuration(p.latencyMs);

    const previewTd = document.createElement('td');
    if (p.hasRenderedImage) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'btn btn-secondary btn-xs';
      btn.textContent = 'View';
      btn.addEventListener('click', () => openPagePreview(state.selectedJobId, p.pageNumber));
      previewTd.append(btn);
    } else {
      previewTd.textContent = '—';
    }

    tr.append(th, statusTd, confTd, timeTd, previewTd);
    els.pagesTbody.append(tr);
  }
}

function parseIssueLine(line) {
  const m = line.match(/^\[([A-Z_]+)\]\s*(?:([A-Z0-9_]+):\s*)?(.*)$/);
  if (!m) return { severity: 'INFO', rule: '', text: line };
  return {
    severity: m[1],
    rule: m[2] ? titleCase(m[2]) : '',
    text: m[3] || line,
  };
}

function renderIssues(job) {
  const issues = job.validationIssues || [];
  els.validationIssuesList.textContent = '';
  if (issues.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = 'All clinical and HL7 FHIR R4 validation checks passed.';
    els.validationIssuesList.append(li);
  } else {
    for (const raw of issues) {
      const { severity, rule, text } = parseIssueLine(raw);
      const li = document.createElement('li');
      const tone = severity === 'ERROR' || severity === 'FATAL' || severity === 'CLINICAL_REJECT'
        ? 'is-error'
        : severity.includes('WARNING') ? 'is-warn' : 'is-info';
      li.className = `issue-card ${tone}`;

      const head = document.createElement('div');
      head.className = 'issue-card-head';

      const sevBadge = document.createElement('span');
      sevBadge.className = `badge ${tone === 'is-error' ? 'badge-failed' : tone === 'is-warn' ? 'badge-review' : 'badge-neutral'}`;
      sevBadge.textContent = severity === 'CLINICAL_WARNING' ? 'Clinical Review'
        : severity === 'CLINICAL_REJECT' ? 'Safety Block'
        : titleCase(severity);
      head.append(sevBadge);

      if (rule) {
        const ruleEl = document.createElement('strong');
        ruleEl.textContent = rule;
        head.append(ruleEl);
      }

      const p = document.createElement('p');
      p.className = 'issue-card-msg';
      p.textContent = humanizeIssueText(text);
      li.append(head, p);
      els.validationIssuesList.append(li);
    }
  }

  const warnings = job.warnings || [];
  els.warningsSection.hidden = warnings.length === 0;
  els.warningsList.textContent = '';
  for (const w of warnings) {
    const li = document.createElement('li');
    li.className = 'issue-card is-info';
    const p = document.createElement('p');
    p.className = 'issue-card-msg';
    p.textContent = w;
    li.append(p);
    els.warningsList.append(li);
  }
}

function formatChangeLabel(field, target) {
  const names = {
    'patient.mrn': 'Patient MRN',
    'patient.dob': 'Patient Date of Birth',
    'observation.date': 'Test Date',
    'observation.code': 'Test Code',
    'observation.value': 'Test Value',
  };
  const base = names[field] || titleCase(field);
  if (target && target !== 'Patient') {
    return `${humanizeObsName(target)} · ${base}`;
  }
  return base;
}

function formatEventDetails(details) {
  if (!details || typeof details !== 'object') return [];
  const labelMap = {
    reviewer: 'Reviewer',
    previousOutcome: 'Previous',
    newOutcome: 'Updated',
    note: 'Note',
    confidence: 'Confidence',
    issuesCount: 'Checks Flagged',
    retryCount: 'Attempt',
    resumablePages: 'Pages Resumed',
    sizeBytes: 'File Size',
    triage: 'Outcome',
    valid: 'Record Valid',
    correctedFields: 'Updated Fields',
    latencyMs: 'Duration',
    model: 'AI Model',
    error: 'Reason',
    attempts: 'Attempts',
  };
  const hasStructuredChanges = Array.isArray(details.changes) && details.changes.length > 0;
  const items = [];
  for (const [k, v] of Object.entries(details)) {
    if (v == null || k === 'sha256' || k === 'filename' || k === 'objectKey' || k === 'changes') continue;
    if (k === 'correctedFields' && hasStructuredChanges) continue;
    if (k === 'dlq') {
      if (v === true) items.push('Queue: Attention Needed');
      continue;
    }
    let formatted = String(v);
    if (k === 'confidence' && typeof v === 'number') formatted = `${Math.round(v * 100)}%`;
    else if (k === 'sizeBytes' && typeof v === 'number') formatted = formatBytes(v);
    else if (k === 'latencyMs' && typeof v === 'number') formatted = formatDuration(v);
    else if (k === 'previousOutcome' || k === 'newOutcome' || k === 'triage') formatted = humanLabel(String(v));
    else if (k === 'valid') formatted = v ? 'Yes' : 'No';
    else if (k === 'correctedFields' && Array.isArray(v)) formatted = v.join(', ');
    else if (k === 'error' && formatted === 'CallNotPermittedException') formatted = 'AI service temporarily paused (circuit breaker)';
    else if (k === 'error' && formatted === 'BulkheadFullException') formatted = 'Queue busy (waiting for capacity)';
    items.push(`${labelMap[k] || titleCase(k)}: ${formatted}`);
  }
  return items;
}

function renderTimeline(events) {
  els.eventsTimeline.textContent = '';
  if (events.length === 0) {
    const li = document.createElement('li');
    li.className = 'empty-muted';
    li.textContent = 'No activity recorded yet.';
    els.eventsTimeline.append(li);
    return;
  }

  for (const ev of events) {
    const li = document.createElement('li');
    const tone =
      ev.eventType.includes('FAILED') || ev.eventType.includes('DLQ') || ev.eventType.includes('REJECTED') ? 'is-error' :
      ev.eventType.includes('COMPLETED') || ev.eventType.includes('APPROVED') ? 'is-ok' :
      ev.eventType.includes('REVIEW') ? 'is-warn' : 'is-info';
    li.className = `timeline-item ${tone}`;

    const head = document.createElement('div');
    head.className = 'timeline-head';
    const type = document.createElement('strong');
    type.textContent = eventLabel(ev.eventType);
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

    const detailItems = formatEventDetails(ev.details);
    if (detailItems.length > 0) {
      const row = document.createElement('div');
      row.className = 'timeline-details';
      for (const item of detailItems) {
        const span = document.createElement('span');
        span.textContent = item;
        row.append(span);
      }
      li.append(row);
    }

    if (Array.isArray(ev.details?.changes) && ev.details.changes.length > 0) {
      const changesList = document.createElement('ul');
      changesList.className = 'audit-changes';
      for (const ch of ev.details.changes) {
        const cli = document.createElement('li');
        cli.className = 'audit-change-row';

        const fieldEl = document.createElement('span');
        fieldEl.className = 'audit-change-field';
        fieldEl.textContent = formatChangeLabel(ch.field, ch.target);

        const beforeEl = document.createElement('span');
        beforeEl.className = 'audit-change-before';
        beforeEl.textContent = ch.before ? ch.before : '(empty)';

        const arrow = document.createElement('span');
        arrow.className = 'muted';
        arrow.setAttribute('aria-label', 'changed to');
        arrow.textContent = '→';

        const afterEl = document.createElement('span');
        afterEl.className = 'audit-change-after';
        afterEl.textContent = ch.after ? ch.after : '(empty)';

        cli.append(fieldEl, beforeEl, arrow, afterEl);
        changesList.append(cli);
      }
      li.append(changesList);
    }

    els.eventsTimeline.append(li);
  }
}

function resetBundleUi() {
  els.bundleSummary.textContent = '';
  els.bundleCode.textContent = '';
  els.bundleViewer.hidden = true;
  els.copyBundleBtn.hidden = true;
  els.downloadBundleBtn.hidden = true;
  els.bundleEmptyMsg.hidden = false;
  els.summaryEmptyMsg.hidden = false;
  els.clinicalSummaryContent.hidden = true;
}

function extractPatientName(patient) {
  const n = patient?.name?.[0];
  if (!n) return 'Unknown Patient';
  if (n.text) return n.text;
  return [...(n.given || []), n.family || ''].filter(Boolean).join(' ') || 'Unknown Patient';
}

function initials(name) {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  if (parts.length === 0) return '?';
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
}

function humanizeIssueText(text) {
  return text
    .replace(/\beffective_date\b/g, 'observation date')
    .replace(/\bdocument_date\b/g, 'document date')
    .replace(/\bprinted_code\b/g, 'code')
    .replace(/\bclinical_status\b/g, 'clinical status')
    .replace(/\bonset_date\b/g, 'onset date');
}

function humanizeUnit(unit) {
  if (!unit) return '';
  return unit
    .replace('mL/min/{1.73_m2}', 'mL/min/1.73 m²')
    .replace('mm[Hg]', 'mmHg')
    .replace('10*3/uL', '×10³/µL')
    .replace('10*6/uL', '×10⁶/µL')
    .replace('u[IU]/mL', 'µIU/mL')
    .replace('Cel', '°C')
    .replace('[degF]', '°F');
}

function humanizeObsName(name) {
  if (!name) return 'Observation';
  if (name.toLowerCase().includes('blood pressure panel')) return 'Blood Pressure';
  return name;
}

function humanizeFlag(code) {
  switch (code) {
    case 'H': return 'High';
    case 'HH': return 'Critical High';
    case 'L': return 'Low';
    case 'LL': return 'Critical Low';
    case 'A': return 'Abnormal';
    case 'N': return 'Normal';
    default: return code;
  }
}

function formatObsValue(obs) {
  if (obs.component && obs.component.length > 0) {
    return obs.component.map((c) => {
      const v = c.valueQuantity?.value ?? c.valueString ?? '—';
      const u = humanizeUnit(c.valueQuantity?.unit || '');
      return `${v}${u ? ' ' + u : ''}`;
    }).join(' / ');
  }
  if (obs.valueQuantity) {
    const u = humanizeUnit(obs.valueQuantity.unit || obs.valueQuantity.code || '');
    return `${obs.valueQuantity.value ?? ''}${u ? ' ' + u : ''}`.trim();
  }
  if (obs.valueString) return obs.valueString;
  if (obs.valueCodeableConcept) return obs.valueCodeableConcept.text || obs.valueCodeableConcept.coding?.[0]?.display || '—';
  return '—';
}

function obsCategoryCode(obs) {
  return obs.category?.[0]?.coding?.[0]?.code || 'laboratory';
}

function renderClinicalSummary(bundle) {
  const resources = (bundle.entry || []).map((e) => e.resource).filter(Boolean);
  const patient = resources.find((r) => r.resourceType === 'Patient');
  const practitioner = resources.find((r) => r.resourceType === 'Practitioner');
  const org = resources.find((r) => r.resourceType === 'Organization');
  const conditions = resources.filter((r) => r.resourceType === 'Condition');
  const medications = resources.filter((r) => r.resourceType === 'MedicationStatement');
  const observations = resources.filter((r) => r.resourceType === 'Observation');
  const provenance = resources.find((r) => r.resourceType === 'Provenance');

  els.summaryEmptyMsg.hidden = true;
  els.clinicalSummaryContent.hidden = false;

  // Patient Banner
  els.patientBanner.textContent = '';
  const main = document.createElement('div');
  main.className = 'patient-main';
  const name = extractPatientName(patient);

  const avatar = document.createElement('div');
  avatar.className = 'patient-avatar';
  avatar.setAttribute('aria-hidden', 'true');
  avatar.textContent = initials(name);

  const info = document.createElement('div');
  const nameEl = document.createElement('div');
  nameEl.className = 'patient-name';
  nameEl.textContent = name;

  const details = document.createElement('div');
  details.className = 'patient-details';
  const mrn = patient?.identifier?.find((i) => i.type?.coding?.[0]?.code === 'MR')?.value || patient?.identifier?.[0]?.value;
  if (patient?.gender) details.append(Object.assign(document.createElement('span'), { textContent: titleCase(patient.gender) }));
  if (patient?.birthDate) details.append(Object.assign(document.createElement('span'), { textContent: `DOB: ${patient.birthDate}` }));
  if (mrn) details.append(Object.assign(document.createElement('span'), { textContent: `MRN: ${mrn}` }));
  info.append(nameEl, details);
  main.append(avatar, info);
  els.patientBanner.append(main);

  if (practitioner || org) {
    const provMeta = document.createElement('div');
    provMeta.className = 'provider-meta';
    if (practitioner) {
      const pName = document.createElement('div');
      pName.className = 'provider-name';
      pName.textContent = practitioner.name?.[0]?.text || extractPatientName(practitioner);
      provMeta.append(pName);
    }
    if (org?.name) {
      const oName = document.createElement('div');
      oName.className = 'provider-org';
      oName.textContent = org.name;
      provMeta.append(oName);
    }
    els.patientBanner.append(provMeta);
  }

  // Summary chips
  els.summaryCounts.textContent = '';
  [
    ['Conditions', conditions.length],
    ['Medications', medications.length],
    ['Observations', observations.length],
  ].forEach(([label, count]) => {
    const chip = document.createElement('span');
    chip.className = 'badge badge-neutral';
    chip.textContent = `${count} ${label}`;
    els.summaryCounts.append(chip);
  });

  // Conditions
  els.conditionsBlock.hidden = conditions.length === 0;
  els.conditionsGrid.textContent = '';
  for (const c of conditions) {
    const card = document.createElement('div');
    card.className = 'clinical-card';
    const top = document.createElement('div');
    top.className = 'clinical-card-top';
    const title = document.createElement('div');
    title.className = 'clinical-card-title';
    title.textContent = c.code?.text || c.code?.coding?.[0]?.display || 'Condition';
    top.append(title);

    const status = c.clinicalStatus?.coding?.[0]?.code;
    if (status) {
      const b = document.createElement('span');
      b.className = `badge ${status === 'active' ? 'badge-review' : 'badge-completed'}`;
      b.textContent = titleCase(status);
      top.append(b);
    }
    card.append(top);

    const meta = document.createElement('div');
    meta.className = 'clinical-card-meta';
    const icd = c.code?.coding?.find((cd) => (cd.system || '').includes('icd-10'))?.code;
    if (icd) {
      const codeEl = document.createElement('span');
      codeEl.className = 'code-tag';
      codeEl.textContent = `ICD-10 ${icd}`;
      meta.append(codeEl);
    }
    if (c.onsetDateTime) meta.append(Object.assign(document.createElement('span'), { textContent: `Onset ${c.onsetDateTime}` }));
    if (meta.childNodes.length > 0) card.append(meta);
    els.conditionsGrid.append(card);
  }

  // Medications
  els.medicationsBlock.hidden = medications.length === 0;
  els.medicationsGrid.textContent = '';
  for (const m of medications) {
    const card = document.createElement('div');
    card.className = 'clinical-card';
    const top = document.createElement('div');
    top.className = 'clinical-card-top';
    const title = document.createElement('div');
    title.className = 'clinical-card-title';
    title.textContent = m.medicationCodeableConcept?.text || m.medicationCodeableConcept?.coding?.[0]?.display || 'Medication';
    top.append(title);

    if (m.status) {
      const b = document.createElement('span');
      b.className = `badge ${m.status === 'active' ? 'badge-completed' : 'badge-neutral'}`;
      b.textContent = titleCase(m.status);
      top.append(b);
    }
    card.append(top);

    const meta = document.createElement('div');
    meta.className = 'clinical-card-meta';
    const sig = m.dosage?.[0]?.text;
    if (sig) meta.append(Object.assign(document.createElement('span'), { textContent: sig }));
    const rx = m.medicationCodeableConcept?.coding?.find((cd) => (cd.system || '').includes('rxnorm'))?.code;
    if (rx) {
      const codeEl = document.createElement('span');
      codeEl.className = 'code-tag';
      codeEl.textContent = `RxNorm ${rx}`;
      meta.append(codeEl);
    }
    if (meta.childNodes.length > 0) card.append(meta);
    els.medicationsGrid.append(card);
  }

  // Observations with category filters
  els.observationsBlock.hidden = observations.length === 0;
  const categories = ['all', ...new Set(observations.map(obsCategoryCode))];
  els.obsCategoryFilters.textContent = '';
  for (const cat of categories) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = `filter-chip ${state.obsCategory === cat ? 'is-active' : ''}`;
    btn.textContent = cat === 'all' ? `All (${observations.length})` : CATEGORY_LABELS[cat] || titleCase(cat);
    btn.addEventListener('click', () => {
      state.obsCategory = cat;
      renderClinicalSummary(bundle);
    });
    els.obsCategoryFilters.append(btn);
  }

  els.observationsTbody.textContent = '';
  const visibleObs = state.obsCategory === 'all'
    ? observations
    : observations.filter((o) => obsCategoryCode(o) === state.obsCategory);

  for (const o of visibleObs) {
    const tr = document.createElement('tr');
    const th = document.createElement('th');
    th.scope = 'row';
    th.textContent = humanizeObsName(o.code?.text || o.code?.coding?.[0]?.display || 'Observation');

    const valTd = document.createElement('td');
    valTd.textContent = formatObsValue(o);

    const refTd = document.createElement('td');
    refTd.className = 'muted';
    refTd.textContent = o.referenceRange?.[0]?.text || '—';

    const flagTd = document.createElement('td');
    const interp = o.interpretation?.[0]?.coding?.[0]?.code;
    if (interp) {
      const fb = document.createElement('span');
      const highLow = interp === 'H' || interp === 'HH' || interp === 'L' || interp === 'LL' || interp === 'A';
      fb.className = `badge ${highLow ? 'badge-review' : 'badge-completed'}`;
      fb.textContent = humanizeFlag(interp);
      flagTd.append(fb);
    } else {
      flagTd.textContent = '—';
    }

    const catTd = document.createElement('td');
    const catCode = obsCategoryCode(o);
    catTd.textContent = CATEGORY_LABELS[catCode] || titleCase(catCode);

    const dateTd = document.createElement('td');
    dateTd.textContent = o.effectiveDateTime || '—';

    const codeTd = document.createElement('td');
    const loinc = o.code?.coding?.find((cd) => (cd.system || '').includes('loinc'))?.code;
    if (loinc) {
      const tag = document.createElement('span');
      tag.className = 'code-tag';
      tag.textContent = loinc;
      codeTd.append(tag);
    } else {
      codeTd.textContent = '—';
    }

    tr.append(th, valTd, refTd, flagTd, catTd, dateTd, codeTd);
    els.observationsTbody.append(tr);
  }

  // Provenance
  els.provenanceDetails.hidden = !provenance;
  els.provenanceBody.textContent = '';
  if (provenance) {
    const model = provenance.agent?.[0]?.who?.display || '—';
    const recorded = provenance.recorded ? formatTime(provenance.recorded) : '—';
    const source = provenance.entity?.[0]?.what?.display || '—';
    const promptExt = provenance.extension?.find((e) => (e.url || '').includes('prompt-version'))?.valueString || '—';
    [
      ['Source Document', source],
      ['AI Model', model],
      ['Prompt Version', promptExt],
      ['Extracted At', recorded],
    ].forEach(([label, val]) => {
      const div = document.createElement('div');
      const l = document.createElement('span');
      l.className = 'prov-item-label';
      l.textContent = label;
      const v = document.createElement('span');
      v.className = 'prov-item-value';
      v.textContent = val;
      div.append(l, v);
      els.provenanceBody.append(div);
    });
  }
}

async function maybeLoadBundle(job) {
  if (state.bundleJobId === job.jobId && state.bundleParsed) {
    renderClinicalSummary(state.bundleParsed);
    return;
  }
  if (job.status !== 'COMPLETED' && job.status !== 'NEEDS_REVIEW' && job.status !== 'REJECTED') {
    resetBundleUi();
    return;
  }

  try {
    const res = await fetch(`${API_BASE}/${job.jobId}/bundle`, { headers: headers() });
    if (!res.ok) {
      resetBundleUi();
      return;
    }
    const text = await res.text();
    const parsed = JSON.parse(text);
    state.bundleText = text;
    state.bundleParsed = parsed;
    state.bundleJobId = job.jobId;

    renderClinicalSummary(parsed);
    if (job.status === 'NEEDS_REVIEW') {
      state.renderedCorrectionJobId = null;
      renderCorrectionFields(job, parsed);
    }

    els.bundleCode.textContent = text;
    els.bundleViewer.hidden = false;
    els.bundleEmptyMsg.hidden = true;
    els.copyBundleBtn.hidden = false;
    els.downloadBundleBtn.hidden = false;

    els.bundleSummary.textContent = '';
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
  } catch {
    resetBundleUi();
  }
}

saveTenant(state.tenantId);
loadJobs();
connectEventStream();
