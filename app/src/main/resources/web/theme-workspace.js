/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
(function () {
'use strict';
const el = id => document.getElementById(id);
// Local viewing only: all theme controls and persistence stay in the existing workspace.
const roomyWorkspace = window.matchMedia('(min-width:1151px) and (min-height:700px)');
function expandWorkspace(expanded) {
  const active = expanded && roomyWorkspace.matches;
  document.body.classList.toggle('workspace-expanded',active);
  el('workspaceExpand').setAttribute('aria-pressed',String(active));
  el('workspaceExpand').textContent = active ? 'Restore workspace' : 'Expand workspace';
}
function resizeWorkspace() {
  const button = el('workspaceExpand');
  if (!roomyWorkspace.matches) {
    expandWorkspace(false);
    if (document.activeElement === button) el('refresh').focus();
  }
  button.hidden = !roomyWorkspace.matches;
}
el('workspaceExpand').onclick = () => expandWorkspace(!document.body.classList.contains('workspace-expanded'));
roomyWorkspace.addEventListener('change',resizeWorkspace);
document.addEventListener('keydown',event => {
  if (event.key === 'Escape' && !event.defaultPrevented) expandWorkspace(false);
});
resizeWorkspace();
const areas = {looks:'Looks',elements:'Elements',colors:'Colors',text:'Text & fonts',pictures:'Pictures',layout:'Layout',sizes:'Sizes & spacing',brand:'Brand details',icons:'Icons'};
const properties = {fill:'Fill',content:'Text & icons',border:'Outline',round:'Corners',height:'Height',width:'Width',opacity:'Opacity'};
const families = {sans:'Sans',serif:'Serif',selawik:'Selawik',monoton:'Monoton',mono:'Monospace',vt323:'VT323'};
const choices = {list:'List',grid:'Grid',carousel:'Carousel',arcade:'Arcade',none:'None',neon:'Neon',drawn:'Drawn'};
let csrf = null, state = null, revision = null, device = null, busy = false, pending = null;
let drafts = Object.create(null), selection = {area:'elements',element:'primaryButton',key:'el.primaryButton.fill',picture:'backdrop.BOTH',advanced:false,screen:'both'};
let storageOk = true, loadEpoch = 0, reading = false, memoryTimer = null;
let textTimer = null, typing = null;
let pcHasLock = false, otherTab = false;
let pcLockUnavailable = false, workspaceLoaded = false;
let lookDraft = null, nameDraft = '';
let identityChanged = false, upload = null, orphan = null, uploadAbort = null;
let uploadActivity = 0, pictureStoreAttempted = false;
let pictureStoreJob = null, pictureStoring = false, pictureStorageOk = true;
let pictureStoreVersion = 0, pictureStoreWaiters = [];
let thumbnailKey = null, thumbnailPending = null, thumbnailEpoch = 0;
const pictureBytes = 32*1024*1024, pictureChunk = 256*1024;
let queuedStore = null, storing = false, storeVersion = 0, storeWaiters = [];
let recoveryBusy = false, recoveryGeneration = 0, recoveryDownloadUrl = null, recoveryReloadRequired = false;
const nativeViews = typeof window.GoldenAgeThemeViews === 'function' ? new window.GoldenAgeThemeViews(request,() => state?.revision ?? null,() => workspaceLoaded && !reading && !otherTab && !busy && !pending && !upload && !typing && !identityChanged && !recoveryReloadRequired,{
  current:() => state?.trial?.id ?? null,
  changed:() => { if (busy || reading || recoveryReloadRequired) return false; refresh(false,true); return true; }
},() => busy || reading || !!pending || !!upload || !!typing || recoveryReloadRequired) : null;
const database = new Promise(resolve => {
  let settled = false;
  const finish = db => { if (settled) { if (db) db.close(); return; } settled = true; clearTimeout(timer); resolve(db); };
  const timer = setTimeout(() => finish(null),2000);
  try {
    const request = indexedDB.open('goldenage-theme-workspace',1);
    request.onupgradeneeded = () => {
      if (settled) request.transaction.abort(); else request.result.createObjectStore('workspaces');
    };
    request.onsuccess = () => finish(request.result);
    request.onerror = request.onblocked = () => finish(null);
  } catch (_) { finish(null); }
});
function status(message) { el('status').textContent = message; el('pairStatus').textContent = message; }
function storageStatus() {
  if (recoveryReloadRequired) {
    el('storageStatus').textContent = 'PC recovery was stored for the earlier workspace. Download any in-page work, then reload this verified page before editing.';
    renderRecovery(); return;
  }
  el('storageStatus').textContent = otherTab ? 'Another editor tab is open on this PC. Close it, then Refresh here to edit.' : memoryTimer !== null || storing || queuedStore ? 'Remembering workspace on this PC…' : !storageOk || !pcHasLock ? 'PC workspace storage is unavailable. Saved device changes are kept; keep this page open for unconfirmed drafts.' : Object.keys(drafts).length || lookDraft || nameDraft ? 'Drafts remembered on this PC.' : '';
  renderRecovery();
}
async function claimPcWorkspace() {
  if (pcHasLock || pcLockUnavailable) return false;
  return new Promise(resolve => {
    try {
      if (!navigator.locks) { pcLockUnavailable = true; resolve(false); return; }
      navigator.locks.request('goldenage-theme-workspace:'+device,{ifAvailable:true},lock => {
        if (!lock) { otherTab = true; resolve(false); return; }
        pcHasLock = true; otherTab = false; resolve(true);
        return new Promise(() => {});
      }).catch(() => { pcLockUnavailable = true; otherTab = false; resolve(false); });
    } catch (_) { pcLockUnavailable = true; otherTab = false; resolve(false); }
  });
}
async function store(value, key, timeout = 2000, remove = false) {
  const db = await database;
  if (!db || !key || (value || remove) && !pcHasLock) return false;
  return new Promise(resolve => {
    let settled = false, tx = null;
    const finish = result => { if (!settled) { settled = true; clearTimeout(timer); resolve(result); } };
    const timer = setTimeout(() => { try { if (tx) tx.abort(); } catch (_) {} finish(false); },timeout);
    try {
      tx = db.transaction('workspaces',value || remove ? 'readwrite' : 'readonly');
      const object = tx.objectStore('workspaces');
      const request = remove ? object.delete(key) : value ? object.put(value,key) : object.get(key);
      let result = null;
      request.onsuccess = () => { result = request.result; };
      tx.oncomplete = () => finish(value || remove ? true : result);
      tx.onerror = tx.onabort = () => finish(false);
    } catch (_) { finish(false); }
  });
}
function emptyRecoveryRecord(value) {
  if (value === null || value === undefined) return true;
  const plain = item => item && typeof item === 'object' && !Array.isArray(item) &&
    [null,Object.prototype].includes(Object.getPrototypeOf(item));
  if (!plain(value) || ![1,2].includes(value.version) || !plain(value.selection) || !plain(value.drafts)) return false;
  const keys = ['version','selection','drafts','revision','lookDraft','nameDraft'];
  if (Object.keys(value).some(key => !keys.includes(key)) ||
      value.version === 2 && keys.some(key => !Object.hasOwn(value,key))) return false;
  if (Object.keys(value.drafts).length || Object.hasOwn(value,'lookDraft') && value.lookDraft !== null ||
      Object.hasOwn(value,'nameDraft') && value.nameDraft !== '') return false;
  if (Object.hasOwn(value,'revision') && value.revision !== null &&
      (!Number.isSafeInteger(value.revision) || value.revision < 0)) return false;
  const selectionKeys = ['area','element','key','picture','advanced','screen'], saved = value.selection;
  if (Object.keys(saved).some(key => !selectionKeys.includes(key)) ||
      value.version === 2 && selectionKeys.some(key => !Object.hasOwn(saved,key))) return false;
  if (Object.hasOwn(saved,'area') && (typeof saved.area !== 'string' || !Object.hasOwn(areas,saved.area)) ||
      Object.hasOwn(saved,'advanced') && typeof saved.advanced !== 'boolean' ||
      Object.hasOwn(saved,'screen') && !['both','main','companion'].includes(saved.screen)) return false;
  if (!saved.advanced && ['sizes','brand','icons'].includes(saved.area)) return false;
  for (const key of ['element','key','picture']) {
    if (Object.hasOwn(saved,key) && (typeof saved[key] !== 'string' || saved[key].length > 64 ||
        key !== 'key' && !saved[key])) return false;
  }
  try { return new TextEncoder().encode(JSON.stringify(value)).length <= 16384; }
  catch (_) { return false; }
}
// The workspace's existing database/lock owns this transaction; decoding has already finished.
async function restorePcWorkRecords(db, key, metadata, picture, owns, timeout = 10000) {
  if (!db) return 'storage';
  if (!key || !owns()) return 'changed';
  return new Promise(resolve => {
    let tx = null, settled = false, failure = 'storage';
    const finish = outcome => { if (!settled) { settled = true; clearTimeout(timer); resolve(outcome); } };
    const timer = setTimeout(() => {
      failure = 'timeout';
      // If commit already won, its completion event remains the only acknowledgement.
      try { tx.abort(); } catch (_) { /* A finished transaction still owns its terminal event. */ }
    },timeout);
    try {
      tx = db.transaction('workspaces','readwrite');
      tx.oncomplete = () => finish('stored');
      tx.onabort = () => finish(failure);
      tx.onerror = () => { failure = 'storage'; };
      const object = tx.objectStore('workspaces');
      let arrived = 0, metadataValue, pictureValue;
      const admit = () => {
        if (++arrived !== 2) return;
        try {
          if (!owns()) { failure = 'changed'; tx.abort(); return; }
          if (!emptyRecoveryRecord(metadataValue) || pictureValue !== undefined) {
            failure = 'occupied'; tx.abort(); return;
          }
          object.put(metadata,key);
          if (picture !== null) object.put(picture,key+':picture-upload');
        } catch (_) { failure = 'storage'; tx.abort(); }
      };
      const readMetadata = object.get(key), readPicture = object.get(key+':picture-upload');
      readMetadata.onsuccess = () => { metadataValue = readMetadata.result; admit(); };
      readPicture.onsuccess = () => { pictureValue = readPicture.result; admit(); };
    } catch (_) {
      if (!tx) finish('storage');
      else { try { tx.abort(); } catch (_) { /* Await the committed/aborted transaction event. */ } }
    }
  });
}
async function pumpStore() {
  if (storing) return;
  storing = true;
  while (queuedStore) {
    const job = queuedStore; queuedStore = null;
    const ok = await store(job.snapshot,job.key);
    const completed = storeWaiters.filter(item => item.version <= job.version);
    storeWaiters = storeWaiters.filter(item => item.version > job.version);
    storageOk = !!ok; storageStatus(); completed.forEach(item => item.resolve(!!ok));
  }
  storing = false; storageStatus();
}
function remember() {
  clearTimeout(memoryTimer); memoryTimer = null;
  if (recoveryReloadRequired) return Promise.resolve(false);
  const snapshot = {version:2,selection:{...selection},drafts:{...drafts},revision:revision,lookDraft:lookDraft,nameDraft:nameDraft};
  const bounded = nameDraft.length <= 48 && Object.keys(drafts).length <= 32 && new TextEncoder().encode(JSON.stringify(snapshot)).length <= 16384;
  if (!bounded) { storageOk = false; storageStatus(); return Promise.resolve(false); }
  const version = ++storeVersion;
  queuedStore = {snapshot:snapshot,key:device,version:version};
  const result = new Promise(resolve => storeWaiters.push({version:version,resolve:resolve}));
  pumpStore(); storageStatus(); return result;
}
function scheduleMemory() {
  if (recoveryReloadRequired) { storageStatus(); return; }
  clearTimeout(memoryTimer); memoryTimer = setTimeout(remember,100); storageStatus();
}
function draftValueAllowed(key, value) {
  return typeof value === 'string' && value.length <= (key === 'icon.pack' ? 256 : 128);
}
function settledTextAllowed(key, value) {
  if (key !== 'icon.pack') return !!value.trim();
  return draftValueAllowed(key,value) && (value === '' || /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$/.test(value));
}
function iconPreference(item) {
  return item.desired === null ? 'No explicit theme preference' : item.desired === '' ? 'App icons' : item.desired;
}
function loadSaved(value) {
  if (!value || ![1,2].includes(value.version) || !value.selection || !value.drafts) return;
  const saved = value.selection;
  if (typeof value.nameDraft === 'string' && value.nameDraft.length <= 48) nameDraft = value.nameDraft;
  const reminder = value.lookDraft;
  if (reminder && ['default','saved','bundled'].includes(reminder.kind) && typeof reminder.label === 'string' && reminder.label.trim() && reminder.label.length <= 128) {
    lookDraft = {kind:reminder.kind,label:reminder.label};
  }
  if (Object.hasOwn(areas,saved.area)) selection.area = saved.area;
  if (typeof saved.element === 'string' && saved.element.length <= 64) selection.element = saved.element;
  if (typeof saved.key === 'string' && saved.key.length <= 64) selection.key = saved.key;
  if (typeof saved.picture === 'string' && saved.picture.length <= 64) selection.picture = saved.picture;
  selection.advanced = saved.advanced === true;
  if (!selection.advanced && ['sizes','brand','icons'].includes(selection.area)) selection.area = 'elements';
  if (['both','main','companion'].includes(saved.screen)) selection.screen = saved.screen;
  const entries = Object.entries(value.drafts);
  if (entries.length <= 32) entries.forEach(([key,raw]) => {
    const draft = typeof raw === 'string' ? {value:raw,action:'set'} : raw;
    if (key.length <= 64 && draft && draftValueAllowed(key,draft.value) && ['set','match'].includes(draft.action)) {
      drafts[key] = {value:draft.value,action:draft.action};
    }
  });
}
function recoverySupport() {
  const fields = new Set(state?.fields.map(item => item.key) || []);
  for (const item of state?.fields || []) if (item.element && item.property) fields.add('all.'+item.property);
  return {fields:fields,elements:new Set((state?.fields || []).filter(item => item.element).map(item => item.element)),
    pictures:new Set((state?.pictures || []).map(item => item.key)),looks:!!state?.looks};
}
function recoveryMetadata() {
  return {version:2,selection:{...selection},drafts:{...drafts},lookDraft:lookDraft && {...lookDraft},nameDraft:nameDraft};
}
function recoveryHasWork() { return !!(Object.keys(drafts).length || nameDraft || lookDraft || upload || pending || orphan); }
function canRestoreRecovery() {
  return !!(state && device && revision !== null && workspaceLoaded && pcHasLock && !otherTab && !identityChanged &&
    !busy && !reading && !recoveryBusy && !recoveryReloadRequired && !pending && !upload && !orphan && !typing &&
    !state.trial && !nativeViews?.navigationBusy && memoryTimer === null && textTimer === null &&
    !storing && !queuedStore && !storeWaiters.length && !pictureStoring && !pictureStoreJob && !pictureStoreWaiters.length);
}
function renderRecovery() {
  const exportable = device && state && !recoveryBusy && (!reading || recoveryReloadRequired) &&
    (!upload || !!upload.plan) && typeof ThemeWorkspaceFile !== 'undefined';
  el('recoveryDownload').disabled = !exportable;
  el('recoveryOpen').disabled = !canRestoreRecovery();
}
function retireRecoveryDownload() {
  if (recoveryDownloadUrl) { URL.revokeObjectURL(recoveryDownloadUrl); recoveryDownloadUrl = null; }
}
async function downloadRecoveryCopy() {
  if (el('recoveryDownload').disabled || recoveryBusy) return;
  const generation = ++recoveryGeneration, key = device;
  const metadata = recoveryMetadata(), picture = upload ? {key:upload.plan.key,blob:upload.blob} : null;
  if (new TextEncoder().encode(JSON.stringify({...metadata,revision:revision})).length > 16384) {
    el('recoveryStatus').textContent = 'This working copy exceeds the PC workspace capacity. Your current work is kept.'; return;
  }
  recoveryBusy = true; retireRecoveryDownload(); renderRecovery();
  el('recoveryStatus').textContent = 'Preparing a copy of unfinished PC work…';
  try {
    const file = await ThemeWorkspaceFile.encode(key,metadata,picture,recoverySupport());
    if (generation !== recoveryGeneration || key !== device) {
      el('recoveryStatus').textContent = 'The editor changed before the copy was offered. Your current work is kept.'; return;
    }
    recoveryDownloadUrl = URL.createObjectURL(file);
    const link = document.createElement('a'); link.href = recoveryDownloadUrl;
    link.download = 'GoldenAge-Retro-PC-work.gar-pc-work.json'; link.hidden = true;
    document.body.appendChild(link); link.click(); link.remove();
    el('recoveryStatus').textContent = 'Recovery copy offered for download. Keep it somewhere you can find again.';
  } catch (error) {
    el('recoveryStatus').textContent = ['invalid','large','support','browser'].includes(error?.code) ? error.message :
      'This PC could not prepare the recovery copy. Your current work is kept.';
  } finally { recoveryBusy = false; renderRecovery(); }
}
async function openRecoveryCopy(file) {
  if (!file || !canRestoreRecovery()) return;
  if (recoveryHasWork()) {
    el('recoveryStatus').textContent = 'Your unfinished PC work is kept. Finish it before opening a recovery copy.'; return;
  }
  const generation = ++recoveryGeneration, key = device, expected = revision, epoch = loadEpoch;
  const metadataVersion = storeVersion, pictureVersion = pictureStoreVersion;
  const owns = () => generation === recoveryGeneration && key === device && expected === revision && epoch === loadEpoch &&
    recoveryBusy && reading && pcHasLock && !otherTab && !identityChanged && !document.hidden && !recoveryHasWork() &&
    metadataVersion === storeVersion && pictureVersion === pictureStoreVersion && memoryTimer === null &&
    !storing && !queuedStore && !pictureStoring && !pictureStoreJob;
  recoveryBusy = true; reading = true; render();
  el('recoveryStatus').textContent = 'Checking the recovery copy…';
  try {
    const decoded = await ThemeWorkspaceFile.decode(file,key,recoverySupport());
    if (!owns()) { el('recoveryStatus').textContent = 'The editor changed while checking the copy. Your current work is kept.'; return; }
    const metadata = {...decoded.workspace,revision:expected};
    if (new TextEncoder().encode(JSON.stringify(metadata)).length > 16384) {
      el('recoveryStatus').textContent = 'This copy exceeds the PC workspace capacity. Your current work and recovery file are kept.'; return;
    }
    let picture = null;
    if (decoded.picture) {
      const image = decoded.picture, command = operation('picture',image.key,null);
      picture = {version:1,plan:{id:command.id,revision:expected,key:image.key,size:image.size,sha256:image.sha256},blob:image.blob};
    }
    const outcome = await restorePcWorkRecords(await database,key,metadata,picture,owns);
    if (outcome === 'stored') {
      if (!owns()) {
        recoveryReloadRequired = true; revision = null;
        el('recoveryStatus').textContent = 'The copy was remembered for its earlier workspace. Download any in-page work, then reload this verified page.';
        return;
      }
      loadSaved(metadata);
      if (picture) upload = {plan:picture.plan,blob:picture.blob,phase:'recovered',unconfirmed:false,
        remembered:true,name:'Recovered picture',offset:0};
      storageOk = true; pictureStorageOk = true;
      el('recoveryStatus').textContent = 'PC work recovered. The device theme is unchanged. Use the draft controls when ready.';
    } else {
      const messages = {occupied:'Your unfinished PC work is kept. Finish it before opening a recovery copy.',
        changed:'The editor changed while checking the copy. Your current work is kept.',
        timeout:'PC recovery timed out before it was remembered. Your current work and recovery file are kept.',
        storage:'This PC could not remember the recovery copy. Your current work and recovery file are kept.'};
      el('recoveryStatus').textContent = messages[outcome] || messages.storage;
    }
  } catch (error) {
    el('recoveryStatus').textContent = ['invalid','large','device','support','browser'].includes(error?.code) ? error.message :
      'PC recovery could not finish. Your saved device theme is unchanged.';
  } finally { reading = false; recoveryBusy = false; render(); storageStatus(); }
}
async function legacyDraft(key) {
  return new Promise(resolve => {
    let settled = false, db = null;
    const finish = result => { if (!settled) { settled = true; clearTimeout(timer); if (db) db.close(); resolve(result); } };
    const timer = setTimeout(() => finish(null),2000);
    try {
      const request = indexedDB.open('goldenage-theme-color');
      request.onupgradeneeded = () => { request.transaction.abort(); finish(null); };
      request.onerror = request.onblocked = () => finish(null);
      request.onsuccess = () => {
        db = request.result;
        if (settled) { db.close(); return; }
        if (!db.objectStoreNames.contains('drafts')) { finish(null); return; }
        const tx = db.transaction('drafts','readonly'), read = tx.objectStore('drafts').get(key);
        let value = null; read.onsuccess = () => { value = read.result; };
        tx.oncomplete = () => finish(value); tx.onerror = tx.onabort = () => finish(null);
      };
    } catch (_) { finish(null); }
  });
}
function draftKey(item) { return item.source === 'all' ? 'all.'+item.property : item.key; }
function renderDrafts() {
  const keys = Object.keys(drafts), previous = el('draftTarget').value;
  const selected = field(), current = selected ? draftKey(selected) : '';
  const wanted = keys.includes(previous) ? previous : keys.includes(current) ? current : keys[0];
  options(el('draftTarget'),keys.map((key,index) => {
    const item = state.fields.find(field => field.key === key);
    return {value:key,label:item ? item.label : 'Older setting '+(index+1)};
  }),wanted);
  el('draftTarget').hidden = !keys.length;
  const draft = drafts[wanted];
  el('draft').hidden = !draft;
  el('draft').textContent = !draft ? 'Try this PC draft' : (draft.action === 'match' ? 'Try matched draft: ' : 'Try PC draft: ')+draft.value;
}

function request(method, path, body, options = {}) {
  if (identityChanged) return Promise.reject(new Error('Handheld identity changed'));
  if (recoveryReloadRequired && method !== 'GET') return Promise.reject(new Error('Reload the PC workspace before editing'));
  const headers = {'Content-Type':'application/json',...options.headers};
  if (csrf) headers['X-Goldenage-CSRF'] = csrf;
  if (method !== 'GET') el('recoveryStatus').textContent = '';
  return fetch(path,{method:method,headers:headers,credentials:'same-origin',signal:options.signal,body:body === undefined ? undefined : options.binary ? body : JSON.stringify(body)});
}
// Derive only absent platform layouts from native declarations; own descriptors always win.
function layoutFields(next) {
  if (!Object.hasOwn(next,'layoutScopes')) return next.fields;
  const scopes = next.layoutScopes, keys = new Set(), fields = next.fields.slice();
  const baseline = fields.find(item => item.key === 'view.default');
  if (!Array.isArray(scopes) || scopes.length > 256 || !baseline || baseline.group !== 'layout' || baseline.kind !== 'select' || !Array.isArray(baseline.options)) {
    throw new Error('Invalid layout choices');
  }
  for (const scope of scopes) {
    if (!scope || Object.keys(scope).sort().join(',') !== 'inherits,key,label' ||
        typeof scope.key !== 'string' || scope.key.length > 64 || !/^view\.[a-z0-9][a-z0-9-]*$/.test(scope.key) ||
        scope.key === 'view.default' || keys.has(scope.key) || scope.inherits !== 'view.default' ||
        typeof scope.label !== 'string' || !scope.label.trim() || scope.label.length > 256) {
      throw new Error('Invalid layout choice');
    }
    keys.add(scope.key);
    if (!fields.some(item => item.key === scope.key)) fields.push({key:scope.key,label:scope.label,
      group:'layout',kind:'select',desired:null,effective:baseline.effective,inherited:true,adjusted:false,
      options:baseline.options.slice(),advanced:true});
  }
  return fields;
}
function lookOptions(next) {
  if (!Object.hasOwn(next,'looks')) return null;
  const looks = next.looks, seen = new Set();
  if (!looks || !Array.isArray(looks.options) || looks.options.length < 1 || looks.options.length > 32 || typeof looks.savedAvailable !== 'boolean') throw new Error('Invalid saved looks');
  if (Object.hasOwn(looks,'naming') && typeof looks.naming !== 'boolean') throw new Error('Invalid naming capability');
  if (Object.hasOwn(looks,'trials') && typeof looks.trials !== 'boolean') throw new Error('Invalid trial capability');
  let defaults = 0;
  for (const choice of looks.options) {
    if (!choice || Object.keys(choice).sort().join(',') !== 'kind,label,value' || !['default','saved','bundled'].includes(choice.kind) ||
        typeof choice.value !== 'string' || !/^[0-9a-f]{32}$/.test(choice.value) || seen.has(choice.value) ||
        typeof choice.label !== 'string' || !choice.label.trim() || choice.label.length > 128) throw new Error('Invalid saved look');
    seen.add(choice.value);
    if (choice.kind === 'default') defaults++;
    else if (choice.kind === 'saved' && !looks.savedAvailable) throw new Error('Unavailable saved look');
    else if (choice.kind === 'bundled' && looks.trials !== true) throw new Error('Unavailable bundled trial');
  }
  if (defaults !== 1) throw new Error('Invalid default look');
  return looks;
}
function trialInfo(next) {
  const trial = next.trial;
  if (trial != null && (next.looks?.trials !== true || typeof trial !== 'object' ||
      Object.keys(trial).sort().join(',') !== 'id,label' || typeof trial.id !== 'string' ||
      !/^[0-9a-f]{32}$/.test(trial.id) || typeof trial.label !== 'string' ||
      !trial.label.trim() || trial.label.length > 128)) throw new Error('Invalid trial state');
  return trial ?? null;
}
function accept(next) {
  if (!next || !Number.isSafeInteger(next.revision) || next.revision < 0 || !Array.isArray(next.fields) || next.fields.length > 512) {
    throw new Error('Invalid device state');
  }
  if (device && next.device && next.device !== device) {
    identityChanged = true; clearThumbnail(); nativeViews?.stop(true);
    throw new Error('Handheld identity changed');
  }
  const fields = layoutFields(next);
  lookOptions(next);
  trialInfo(next);
  const changedTrial = (state?.trial?.id ?? null) !== (next.trial?.id ?? null);
  state = {...next,fields:fields}; revision = next.revision;
  if (changedTrial) nativeViews?.reset();
  nativeViews?.changed();
  if (typeof next.device === 'string' && next.device) device = next.device;
}
function field() { return state && state.fields.find(item => item.key === selection.key); }
function visible(item) {
  if (selection.area === 'text') return item.group === 'text' || ['metric.bodySp','metric.titleSp','metric.captionSp'].includes(item.key);
  if (item.group !== selection.area) return false;
  if (selection.advanced) return true;
  if (item.advanced) return false;
  if (item.group === 'colors') return ['background','surface','text','muted','accent','focus','inset'].some(name => item.key === 'color.'+name);
  return true;
}
function options(node, values, current) {
  node.replaceChildren();
  values.forEach(item => {
    const option = document.createElement('option');
    option.value = item.value; option.textContent = item.label; node.appendChild(option);
  });
  if (values.some(item => item.value === current)) node.value = current;
}
function selectField(key) { if (reading) return; selection.key = key; scheduleMemory(); render(); }
function showScreens() {
  nativeViews?.select(selection.screen);
  el('mainView').hidden = selection.screen === 'companion';
  el('companionView').hidden = selection.screen === 'main';
  el('companionView').style.maxWidth = selection.screen === 'companion' ? '1000px' : '';
  document.querySelectorAll('[data-screen]').forEach(button => button.setAttribute('aria-pressed',String(button.dataset.screen === selection.screen)));
}
function renderSelectors() {
  if (selection.area === 'looks' && !state.looks) selection.area = 'elements';
  document.querySelector('[data-area=looks]').hidden = !state.looks;
  document.querySelectorAll('[data-area]').forEach(button => {
    if (button.dataset.area === selection.area) button.setAttribute('aria-current','page'); else button.removeAttribute('aria-current');
  });
  document.querySelectorAll('[data-advanced]').forEach(node => { node.hidden = !selection.advanced; });
  el('advanced').checked = selection.advanced;
  el('areaName').textContent = areas[selection.area];
  const elementMode = selection.area === 'elements';
  el('elementRow').hidden = !elementMode; el('targetRow').hidden = elementMode || selection.area === 'looks';
  el('propertyButtons').hidden = !elementMode;
  let fields = state.fields.filter(visible);
  if (elementMode) {
    const elements = new Map();
    fields.filter(item => item.element).forEach(item => elements.set(item.element,item.elementLabel || item.label.split(':')[0]));
    if (!elements.has(selection.element)) selection.element = elements.keys().next().value;
    options(el('element'),Array.from(elements,([value,label]) => ({value,label})),selection.element);
    fields = fields.filter(item => item.element === selection.element && (selection.advanced || ['fill','content','border'].includes(item.property)));
  }
  if (!fields.some(item => item.key === selection.key)) selection.key = fields.length ? fields[0].key : '';
  if (elementMode) {
    el('propertyButtons').replaceChildren();
    fields.forEach(item => {
      const button = document.createElement('button'); button.type = 'button';
      button.textContent = properties[item.property] || item.label; button.disabled = reading;
      button.setAttribute('aria-pressed',String(item.key === selection.key));
      button.onclick = () => selectField(item.key); el('propertyButtons').appendChild(button);
    });
  } else options(el('target'),fields.map(item => ({value:item.key,label:item.label})),selection.key);
  const hidden = state.fields.filter(item => item.desired !== null && !visible(item)).length;
  el('hiddenEdits').textContent = hidden ? hidden+' other customized settings are kept.' : '';
  el('hiddenEdits').hidden = selection.area === 'looks';
}
function renderLooks(disabled) {
  const show = selection.area === 'looks' && !!state.looks;
  el('lookChoices').hidden = !show;
  if (!show) return;
  el('inspectorTitle').textContent = 'Looks';
  const previous = el('lookChoice').value;
  options(el('lookChoice'),[{value:'',label:state.trial ? 'Trying '+state.trial.label : 'Choose a look…'},...state.looks.options.map(choice => ({value:choice.value,label:choice.kind === 'saved' ? 'Saved · '+choice.label : choice.kind === 'bundled' ? 'Bundled · '+choice.label : choice.label}))],previous);
  const chosen = state.looks.options.find(choice => choice.value === el('lookChoice').value);
  el('lookChoice').disabled = disabled || !!state.trial;
  el('useLook').disabled = disabled || !!state.trial || !chosen || !!upload || !!orphan;
  el('useLook').textContent = chosen?.kind === 'bundled' ? 'Try this look' : 'Use look';
  el('lookDescription').textContent = state.trial ? 'Previewing · '+state.trial.label : chosen ? (chosen.kind === 'bundled' ? 'Bundled · ' : chosen.kind === 'saved' ? 'Saved · ' : '')+chosen.label : '';
  el('lookReminder').textContent = lookDraft ? 'PC reminder: '+lookDraft.label+'.' : '';
  el('lookAvailability').textContent = state.trial ? 'Keep or cancel this trial before making other theme edits. A lost PC connection cancels the preview.' : !state.looks.savedAvailable ? 'Saved looks are unavailable here. Open Theming on the handheld to review them. Your saved looks are kept.' : upload ? 'Finish or discard your picture draft before using a look.' : '';
}
function namingChoice(text, looks) {
  if (!looks || looks.naming !== true) return null;
  const name = text.trim(), saved = looks.options.filter(choice => choice.kind === 'saved');
  const target = saved.find(choice => choice.label === name);
  return {name:name,key:target?.value ?? 'look',existing:!!target,full:!target && saved.length >= 20,
    valid:looks.savedAvailable && name.length > 0 && name.length <= 48 && !/[\u0000-\u001f\u007f-\u009f]/.test(name) &&
      Array.from(name).every(char => char.length === 2 || !/[\uD800-\uDFFF]/.test(char))};
}
function renderNaming(disabled) {
  const choice = namingChoice(nameDraft,state.looks);
  el('namePanel').hidden = !choice;
  if (!choice) return;
  if (el('lookName').value !== nameDraft) el('lookName').value = nameDraft;
  el('lookName').disabled = disabled || !!upload || !state.looks.savedAvailable;
  el('nameLook').disabled = disabled || !!upload || !choice.valid || choice.full;
  el('nameLook').textContent = choice.existing ? 'Update saved look' : 'Name this look';
  el('nameHint').textContent = state.trial ? 'Keep or cancel the trial before naming. Your unfinished name stays on this PC.' : !state.looks.savedAvailable ? 'Saved names are unavailable. Your saved looks are kept on the handheld.' : upload ? 'Finish or discard your picture draft before naming this look.' : choice.full ? 'You have 20 saved looks. Enter an existing name to update, or manage saved looks on your handheld.' : nameDraft && !choice.valid ? 'Use a short name with complete, visible characters.' : choice.existing ? 'Updates the saved copy named '+choice.name+'. Your current theme stays as it is.' : 'Keeps a reusable copy of your current look.';
}
function renderControl() {
  const item = field(); el('fieldControl').hidden = !item;
  if (!item) { el('inspectorTitle').textContent = areas[selection.area]; return; }
  el('inspectorTitle').textContent = selection.area === 'pictures' ? 'Pictures' : item.elementLabel || item.label.split(':')[0];
  const dependency = item.key === 'icon.pack';
  el('fieldLabel').textContent = dependency ? 'Icon pack package ID' : item.element ? properties[item.property] || item.label : item.label;
  const value = item.desired !== null ? item.desired : item.effective;
  const font = item.key.startsWith('font.');
  ['colorControl','number','text','choice','fontControl'].forEach(id => { el(id).hidden = true; });
  el('fieldLabel').htmlFor = font ? 'family' : item.kind === 'color' ? 'color' : item.kind === 'number' ? 'number' : item.kind === 'select' ? 'choice' : 'text';
  if (item.kind === 'color') {
    el('colorControl').hidden = false;
    el('color').value = item.pickerColor;
    el('noFill').hidden = !item.allowsNone;
  } else if (item.kind === 'number') {
    el('number').hidden = false; el('number').min = item.min; el('number').max = item.max;
    el('number').value = value === null ? '' : value;
  } else if (font) {
    el('fontControl').hidden = false;
    const parts = String(value || '').split(':');
    options(el('family'),Object.entries(families).map(([value,label]) => ({value,label})),parts[0]);
    options(el('weight'),['400','500','600','700','800','900'].map(value => ({value,label:value})),parts[1]);
    el('weightRow').hidden = !selection.advanced;
  } else if (item.kind === 'select') {
    el('choice').hidden = false;
    options(el('choice'),item.options.map(value => ({value,label:choices[value] || value})),value);
  } else {
    el('text').hidden = false; el('text').maxLength = item.maxLength || 128; el('text').value = value === null ? '' : value;
    el('text').placeholder = dependency ? 'com.example.iconpack' : '';
  }
  const shown = item.effective === 'none' ? 'No fill' : item.effective === null ? 'Mixed / theme default' : item.effective;
  el('value').textContent = dependency ? (revision === null ? 'Last read preference: ' : 'Saved preference: ')+iconPreference(item) : (revision === null ? 'Last read: ' : 'On device: ')+shown;
  el('dependencyHint').hidden = !dependency;
  el('dependencyHint').textContent = dependency ? 'Enter a package ID you know. Installed apps stay private. This does not install an icon pack.' : '';
  el('inheritance').textContent = dependency ? 'The handheld uses app icons if this pack is unavailable.' : item.source === 'all' ? 'Matches all elements.' : item.inherited ? 'Uses the theme default.' : 'Your own value.';
  el('correction').hidden = !item.adjusted;
  el('correction').textContent = item.adjusted ? 'Requested '+(item.requested || item.desired)+'. The device uses '+shown+' to keep its supported appearance.' : '';
  el('match').hidden = !item.element;
  el('match').textContent = item.source === 'all' ? 'Keep the displayed value only here' : 'Match this value across elements';
  el('resetField').textContent = dependency ? 'Use app icons' : item.source === 'all' ? 'Use theme default for matched elements' : 'Use theme default';
  el('resetField').disabled = busy || reading || otherTab || identityChanged || revision === null || item.inherited && item.source !== 'all' && !dependency;

}
function render() {
  clearTimeout(textTimer); textTimer = null; typing = null;
  ['element','target','advanced','draftTarget'].forEach(id => { el(id).disabled = reading; });
  el('element').disabled = busy || reading || !!pending || !!upload || !!typing || !!nativeViews?.navigationBusy;
  document.querySelectorAll('[data-area],[data-screen]').forEach(button => { button.disabled = reading; });
  if (!state) return;
  renderSelectors(); nativeViews?.setElementTarget(selection.element); renderControl(); renderDrafts(); showScreens(); renderPictures(); renderUpload();
  const disabled = busy || reading || otherTab || identityChanged || revision === null;
  renderLooks(disabled); renderNaming(disabled || !!state.trial);
  el('trialActions').hidden = !state.trial; el('trialLabel').hidden = !state.trial;
  el('trialLabel').textContent = state.trial ? 'Trying '+state.trial.label+' · preview only' : '';
  el('keepTrial').disabled = disabled; el('cancelTrial').disabled = disabled;
  el('undo').hidden = !!state.trial; el('undoDepth').hidden = !!state.trial;
  ['color','number','text','choice','family','weight','noFill','match','draft','resetField'].forEach(id => { el(id).disabled = disabled || !!state.trial || id === 'resetField' && field()?.inherited && field()?.source !== 'all' && field()?.key !== 'icon.pack'; });
  el('undo').disabled = disabled || !!state.trial || !state.canUndo;
  el('undoDepth').textContent = state.undoDepth ? state.undoDepth+(state.undoDepth === 1 ? ' change available to Undo' : ' changes available to Undo') : 'No editor change to Undo';
  el('refresh').disabled = busy || reading;
  el('retry').disabled = busy || reading || otherTab || identityChanged;
  if (recoveryReloadRequired) {
    document.querySelectorAll('#editor button,#editor input,#editor select').forEach(control => { control.disabled = true; });
  }
  renderRecovery();
}
async function refresh(initial, preservePending = false) {
  if (busy || reading) return;
  reading = true;
  const uncertain = preservePending ? pending : null;
  const epoch = ++loadEpoch;
  revision = null; render(); status('Reading your handheld…');
  try {
    const pairing = await request('GET','/state');
    if (!pairing.ok) throw new Error();
    const peer = await pairing.json();
    if (!peer.paired) {
      csrf = null; el('pair').hidden = false; el('editor').hidden = true;
      status('Connect with the code currently shown on your handheld. Your PC drafts are kept.');
      return;
    }
    csrf = peer.csrf;
    const response = await request('GET','/theme/workspace');
    if (!response.ok) throw new Error();
    const next = await response.json();
    if (epoch !== loadEpoch) return;
    accept(next); pending = uncertain; el('retry').hidden = !uncertain;
    if (uncertain) revision = null;
    const wasOtherTab = otherTab, acquired = await claimPcWorkspace();
    if (!workspaceLoaded || acquired && wasOtherTab) {
      drafts = Object.create(null); lookDraft = null; nameDraft = '';
      const saved = await store(null,device);
      if (epoch !== loadEpoch) return;
      loadSaved(saved); storageOk = saved !== false;
      if (!saved) {
        const older = await legacyDraft(device);
        if (epoch !== loadEpoch) return;
        if (older && older.confirmed === false && /^#[0-9a-fA-F]{6}$/.test(older.color)) {
          drafts['el.primaryButton.fill'] = {value:older.color,action:'set'};
          remember();
        }
      }
      if (!selection.advanced && ['sizes','brand','icons'].includes(selection.area)) selection.area = 'elements';
      await loadPictureWork();
      workspaceLoaded = true;
    }
    await findDeviceUpload();
    render(); storageStatus();
    status(uncertain ? 'Current device view read. An earlier operation is unconfirmed; Retry checks it, or Refresh to start from this state.' : upload ? 'Device state read. A PC picture draft is available; nothing has been reapplied.' : Object.keys(drafts).length || lookDraft || nameDraft ? 'Device state read. Your PC drafts are available; nothing has been reapplied.' : 'Current theme read from the device.');
  } catch (_) {
    revision = null; clearThumbnail(); render(); status(identityChanged ? 'The handheld’s identity changed. Reopen its verified address before continuing. Your earlier PC work is kept.' : 'Cannot read computer editing. Keep the editor open on the handheld; if repair is offered there, repair and reconnect.');
   } finally { reading = false; render(); }
}
function picture() { return state?.pictures?.find(item => item.key === selection.picture); }
function clearThumbnail() {
  thumbnailEpoch++; thumbnailKey = null; thumbnailPending = null;
  el('pictureThumb').hidden = true; el('pictureThumb').width = 0;
  el('picturePreviewStatus').textContent = '';
}
async function thumbnail(item) {
  const key = item.key+':'+item.imageId;
  if (revision === null) return;
  if (thumbnailKey === key) {
    el('picturePreviewStatus').textContent = 'Saved picture · still preview'; return;
  }
  if (thumbnailPending === key) {
    el('picturePreviewStatus').textContent = 'Reading saved picture preview…'; return;
  }
  clearThumbnail(); thumbnailPending = key;
  const epoch = thumbnailEpoch, expected = revision;
  el('picturePreviewStatus').textContent = 'Reading saved picture preview…';
  let bitmap = null;
  try {
    const response = await request('GET','/theme/picture/thumbnail?key='+encodeURIComponent(item.key)+'&revision='+expected);
    const length = Number(response.headers.get('Content-Length'));
    if (!response.ok || response.headers.get('Content-Type') !== 'image/png' || !Number.isSafeInteger(length) || length < 1 || length > 1024*1024) throw new Error();
    const blob = await response.blob(); if (blob.size !== length) throw new Error();
    bitmap = await createImageBitmap(blob);
    if (epoch !== thumbnailEpoch || revision !== expected || picture()?.key !== item.key) return;
    const canvas = el('pictureThumb'); canvas.width = bitmap.width; canvas.height = bitmap.height;
    canvas.getContext('2d').drawImage(bitmap,0,0); canvas.hidden = false;
    el('pictureEmpty').hidden = true; el('picturePreviewStatus').textContent = 'Saved picture · still preview';
    thumbnailKey = key;
  } catch (_) {
    if (epoch === thumbnailEpoch) el('picturePreviewStatus').textContent = 'Saved picture preview unavailable. Your device picture is kept.';
  } finally { if (bitmap) bitmap.close(); if (epoch === thumbnailEpoch) thumbnailPending = null; }
}
function renderPictures() {
  const pictures = Array.isArray(state.pictures) ? state.pictures : [];
  const shown = pictures.filter(item => selection.advanced || !item.advanced);
  const order = {'backdrop.BOTH':0,'backdrop.MAIN':1,'backdrop.COMPANION':2};
  shown.sort((a,b) => (order[a.key] ?? 3)-(order[b.key] ?? 3) || a.label.localeCompare(b.label));
  if (!shown.some(item => item.key === selection.picture)) selection.picture = shown[0]?.key || '';
  options(el('pictureTarget'),shown.map(item => ({value:item.key,label:item.label})),selection.picture);
  const visible = selection.area === 'pictures' && shown.length > 0;
  el('picturePanel').hidden = !visible;
  const item = picture(), disabled = busy || reading || otherTab || identityChanged || revision === null || !!state.trial;
  el('pictureTarget').disabled = disabled;
  el('pictureChoose').disabled = disabled || !!upload || !!orphan;
  el('pictureRestore').hidden = !item?.restore;
  el('pictureDefault').hidden = !item?.own;
  el('pictureRestore').disabled = disabled; el('pictureDefault').disabled = disabled;
  if (!visible || !item) { clearThumbnail(); return; }
  el('pictureBox').setAttribute('aria-label','Picture drop box: '+item.label);
  el('pictureSource').textContent = item.source === 'own' ? 'Your saved picture.' : item.source === 'shared' ? 'Uses the shared background.' : 'Using the theme artwork.';
  el('pictureEmpty').hidden = !el('pictureThumb').hidden;
  if (!item.hasPicture) { clearThumbnail(); el('pictureEmpty').hidden = false; el('picturePreviewStatus').textContent = ''; }
  else if (revision !== null && !identityChanged) thumbnail(item);
  else el('picturePreviewStatus').textContent = 'Reconnect to read the current picture.';
}
async function pumpPictureStore() {
  if (pictureStoring) return;
  pictureStoring = true;
  while (pictureStoreJob) {
    const job = pictureStoreJob; pictureStoreJob = null;
    pictureStorageOk = !!await store(job.value,job.key,10000,job.value === null);
    if (job.value?.plan?.id && upload && job.value.plan.id === upload.plan?.id) upload.remembered = pictureStorageOk;
    const completed = pictureStoreWaiters.filter(item => item.version <= job.version);
    pictureStoreWaiters = pictureStoreWaiters.filter(item => item.version > job.version);
    completed.forEach(item => item.resolve(pictureStorageOk));
  }
  pictureStoring = false; renderUpload();
  renderRecovery();
}
function rememberPicture(value) {
  pictureStoreAttempted = true;
  const version = ++pictureStoreVersion;
  pictureStoreJob = {value:value,key:device+':picture-upload',version:version};
  const result = new Promise(resolve => pictureStoreWaiters.push({version:version,resolve:resolve}));
  pumpPictureStore(); renderUpload(); return result;
}
async function loadPictureWork() {
  const saved = await store(null,device+':picture-upload',10000);
  pictureStorageOk = saved !== false;
  upload = null;
  const plan = saved?.plan, blob = saved?.blob;
  const target = typeof plan?.key === 'string' && plan.key.length <= 64 && /^(backdrop\.(BOTH|MAIN|COMPANION)|overlay\.[a-z0-9_-]+)$/.test(plan.key);
  if (saved?.version === 1 && blob instanceof Blob && blob.size > 0 && blob.size <= pictureBytes && blob.size === plan?.size && target && /^[0-9a-f]{32}$/.test(plan.id) && /^[0-9a-f]{64}$/.test(plan.sha256) && Number.isSafeInteger(plan.revision) && plan.revision >= 0) {
    upload = {plan:{id:plan.id,revision:plan.revision,key:plan.key,size:plan.size,sha256:plan.sha256},blob:blob,phase:'recovered',unconfirmed:true,remembered:true,name:'Remembered picture',offset:0};
  }
}
async function findDeviceUpload() {
  orphan = null;
  try {
    const response = await request('GET','/theme/picture/progress');
    if (!response.ok) return;
    const next = await response.json();
    if (/^[0-9a-f]{32}$/.test(next.id) && state.pictures?.some(item => item.key === next.key) && next.id !== upload?.plan?.id) orphan = next;
  } catch (_) { /* Receiving may have closed; ordinary refresh still owns its failure message. */ }
}
function renderUpload() {
  const active = upload && ['preparing','staging','saving'].includes(upload.phase);
  const failed = upload && !active;
  const blocked = busy || reading || otherTab || identityChanged;
  el('uploadControls').hidden = !upload && !orphan;
  el('uploadProgress').hidden = !active;
  el('uploadProgress').value = upload?.plan ? (upload.offset || 0)/upload.plan.size : 0;
  const targetAvailable = !!state?.pictures?.some(item => item.key === upload?.plan?.key);
  el('uploadRetry').hidden = !failed || !upload.plan; el('uploadRetry').disabled = blocked || !!orphan || !targetAvailable;
  el('uploadCancel').hidden = !active || upload.phase === 'saving'; el('uploadCancel').disabled = otherTab;
  el('uploadDiscard').hidden = !failed; el('uploadDiscard').disabled = blocked;
  el('uploadNew').hidden = !failed || !upload.conflict; el('uploadNew').disabled = blocked || revision === null || !targetAvailable;
  el('orphanCancel').hidden = !orphan; el('orphanCancel').disabled = blocked;
  el('uploadMemoryStatus').textContent = pictureStoring || pictureStoreJob ? 'Remembering picture work on this PC…' : !pictureStorageOk || !pcHasLock ? (upload ? 'PC picture storage is unavailable. Keep this page open for the unfinished picture.' : pictureStoreAttempted ? 'PC picture work could not be updated. Saved device pictures are kept.' : '') : upload ? upload.remembered ? (targetAvailable ? 'Picture draft remembered on this PC. Retry checks this same change.' : 'Picture draft kept on this PC. Its earlier target is unavailable on this device build.') : 'This picture is still in this page; it has not been remembered on the PC yet.' : orphan ? 'An unfinished device upload can be discarded without changing the saved picture.' : '';
}
function pictureFailure(candidate, response, reply) {
  if (response.status >= 400) candidate.unconfirmed = false;
  candidate.conflict = response.status === 409;
  if ([401,403,409].includes(response.status)) { revision = null; clearThumbnail(); }
  const words = {toolarge:'That picture is too large.',toomanypixels:'That picture has too many pixels.',notapicture:'The handheld could not decode that picture.',noseethrough:'Choose an overlay with transparent areas.',noroom:'The handheld does not have enough free space.',notsaved:'The picture could not be saved. Your current picture is kept.',incomplete:'The picture did not arrive intact.'};
  const message = words[String(reply?.outcome || '').toLowerCase()] || (candidate.conflict ? 'The device or pending upload changed. Refresh before retrying.' : 'The handheld could not accept that picture.');
  throw new Error(message);
}
async function runPicture(candidate) {
  if (busy || reading || otherTab || identityChanged || !candidate.plan) return;
  const activity = ++uploadActivity;
  busy = true; candidate.cancelled = false; candidate.phase = 'staging'; uploadAbort = new AbortController(); render();
  try {
    let response = await request('POST','/theme/picture/start',candidate.plan,{signal:uploadAbort.signal});
    let reply = await response.json().catch(() => null);
    if (!response.ok) pictureFailure(candidate,response,reply);
    if (!Number.isSafeInteger(reply.offset) || reply.offset < 0 || reply.offset > candidate.plan.size) throw new Error('Invalid picture progress.');
    candidate.offset = reply.offset;
    while (!reply.completed && candidate.offset < candidate.plan.size) {
      if (candidate.cancelled || upload !== candidate) return;
      status('Sending picture… '+Math.round(candidate.offset/candidate.plan.size*100)+'%'); renderUpload();
      const bytes = await candidate.blob.slice(candidate.offset,Math.min(candidate.offset+pictureChunk,candidate.plan.size)).arrayBuffer();
      const digest = await pictureDigest(bytes);
      if (candidate.cancelled || upload !== candidate) return;
      response = await request('PUT','/theme/picture/chunk',bytes,{binary:true,signal:uploadAbort.signal,headers:{'Content-Type':'application/octet-stream','X-Goldenage-Upload':candidate.plan.id,'X-Goldenage-Offset':String(candidate.offset),'X-Goldenage-SHA256':digest}});
      reply = await response.json().catch(() => null);
      if (!response.ok) pictureFailure(candidate,response,reply);
      if (reply.offset !== candidate.offset+bytes.byteLength) throw new Error('The picture offset changed. Retry checks the same upload.');
      candidate.offset = reply.offset;
    }
    if (candidate.cancelled || upload !== candidate) return;
    candidate.phase = 'saving'; candidate.unconfirmed = true; status('Saving picture to device…'); renderUpload();
    response = await request('POST','/theme/picture/finish',{id:candidate.plan.id},{signal:uploadAbort.signal});
    reply = await response.json().catch(() => null);
    if (!response.ok || reply?.outcome !== 'saved') pictureFailure(candidate,response,reply);
    accept(reply); upload = null; orphan = null; rememberPicture(null);
    status('Picture saved on device.');
  } catch (error) {
    if (upload !== candidate || candidate.cancelled) return;
    candidate.phase = 'failed'; status(candidate.unconfirmed && !candidate.conflict ? 'Picture save unconfirmed. Retry checks this same change.' : error.message || 'Picture upload unconfirmed. Retry checks the same upload.');
  } finally { if (uploadActivity === activity) { busy = false; uploadAbort = null; render(); } }
}
async function pictureDigest(bytes) {
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256',bytes));
  return Array.from(digest,byte => byte.toString(16).padStart(2,'0')).join('');
}
async function choosePicture(file) {
  const target = picture();
  if (!target || busy || reading || otherTab || identityChanged || upload || orphan || revision === null || state?.trial) return;
  if (!file || file.size < 1 || file.size > pictureBytes) { status('Choose one picture up to 32 MiB.'); return; }
  const candidate = {blob:file,plan:null,phase:'preparing',offset:0,unconfirmed:false,remembered:false};
  uploadActivity++; upload = candidate; busy = true; render();
  try {
    status('Preparing picture…');
    const bytes = await file.arrayBuffer(), sha = await pictureDigest(bytes);
    if (candidate.cancelled || upload !== candidate) return;
    const command = operation('picture',target.key,null);
    candidate.blob = new Blob([bytes],{type:file.type || 'application/octet-stream'});
    candidate.plan = {id:command.id,revision:command.revision,key:target.key,size:candidate.blob.size,sha256:sha};
    rememberPicture({version:1,plan:candidate.plan,blob:candidate.blob});
    busy = false; await runPicture(candidate);
  } catch (_) {
    if (upload === candidate) { candidate.phase = 'failed'; busy = false; render(); status('This browser could not prepare that picture. Choose it again from the verified HTTPS page.'); }
  }
}
async function stopPicture(discard) {
  const candidate = upload;
  if (!candidate || candidate.phase === 'saving' || otherTab) return;
  uploadActivity++; candidate.cancelled = true; uploadAbort?.abort();
  upload = null; busy = true; render();
  try { if (candidate.plan) await request('POST','/theme/picture/cancel',{id:candidate.plan.id}); } catch (_) { }
  const cleared = await rememberPicture(null); busy = false;
  await findDeviceUpload(); render();
  status(!cleared ? 'Upload stopped. The current device picture is kept; this PC could not clear its working copy.' : discard ? 'PC picture draft discarded. Any saved device picture is kept.' : 'Upload stopped. The current device picture is kept.');
}

function operation(action, key, value) {
  const bytes = new Uint8Array(16); crypto.getRandomValues(bytes);
  const command = {id:Array.from(bytes,n => n.toString(16).padStart(2,'0')).join(''),revision:revision,action:action};
  if (action !== 'undo') { command.key = key; command.value = value; }
  return command;
}
async function send(command) {
  if (busy || reading || otherTab || identityChanged || !state || !Number.isSafeInteger(command.revision)) return;
  if (state.trial && !['keep','cancel'].includes(command.action) && !(command.action === 'try' && pending === command)) return;
  busy = true; pending = command; el('retry').hidden = true; render();
  status(command.action === 'try' ? 'Starting a temporary preview…' : command.action === 'cancel' ? 'Cancelling preview…' : 'Saving to device…');
  if (['set','match'].includes(command.action) && command.value !== null) drafts[command.key] = {value:command.value,action:command.action};
  remember();
  try {
    const response = await request('POST','/theme/workspace',command);
    if (!response.ok) {
      if (command.action === 'keep' && response.status === 503) {
        const refused = await response.json();
        if (refused.outcome !== 'notSaved') throw new Error('Unknown trial result');
        accept(refused); el('retry').hidden = false;
        status('Not kept. Retry Keep, or cancel this trial. Your saved theme is unchanged.');
      } else if (command.action === 'name' && response.status === 422) {
        const refusal = await response.json(); accept(refusal); pending = null;
        status(refusal.outcome === 'nameExists' ? 'That name now exists. Your input is kept; choose Update saved look deliberately, or enter a different name.' : refusal.outcome === 'namesFull' ? 'No name was replaced. Enter an existing name to update, or manage saved looks on your handheld.' : 'This name could not be accepted. Your input and saved looks are kept.');
        remember();
      } else if (response.status === 503) {
        revision = null; el('retry').hidden = false;
        status('Not saved on device. Retry the same change, or refresh. Your existing theme is kept.');
      } else {
        pending = null; revision = null;
        status(response.status === 409 ? 'The device changed. Your draft stays in this page. Refresh before editing again.' : 'The device could not accept that value. Refresh, then choose another value.');
      }
      return;
    }
    const reply = await response.json();
    const expected = command.action === 'try' ? 'trying' : command.action === 'cancel' ? 'cancelled' : 'saved';
    if (reply.outcome !== expected) throw new Error('Missing operation acknowledgement');
    accept(reply);
    pending = null;
    if (!['undo','try','keep','cancel'].includes(command.action)) delete drafts[command.key];
    if (command.action === 'look') lookDraft = null;
    if (command.action === 'name') nameDraft = '';
    remember();
    status(command.action === 'try' ? 'Temporary preview on the handheld. Keep it or cancel to return to your saved theme.' : command.action === 'cancel' ? 'Trial cancelled. Your saved theme is back.' : command.action === 'name' ? 'Named copy saved on device. Your theme was already saved.' : 'Saved on device.');
  } catch (_) {
    revision = null; el('retry').hidden = false;
    status(command.action === 'undo' ? 'Undo unconfirmed. Retry checks the same operation.' : ['try','cancel'].includes(command.action) ? 'Trial response unconfirmed. Retry checks the same operation; a lost connection eventually cancels a preview.' : 'Save unconfirmed. Keep this page open; Retry checks the same operation.');
  } finally { busy = false; render(); }
}
function edit(value) { const item = field(); if (item && revision !== null && !busy && !reading && !otherTab && !identityChanged) send(operation('set',item.source === 'all' ? 'all.'+item.property : item.key,value)); }
function draft(value) { const item = field(); if (item && !busy && !reading && !otherTab) { drafts[draftKey(item)] = {value:value,action:'set'}; scheduleMemory(); } }
function finishTyping() {
  const settled = typing;
  clearTimeout(textTimer); textTimer = null; typing = null;
  if (settled && !busy && !reading && revision === settled.revision && field()?.key === settled.field && settledTextAllowed(settled.key,settled.value) && el('text').checkValidity()) {
    send(operation('set',settled.key,settled.value));
  }
}
el('pairButton').onclick = async () => {
  el('pairButton').disabled = true;
  try {
    const response = await request('POST','/pair',{code:el('code').value,remember:false,name:''}); el('code').value = '';
    if (!response.ok) { status('Not paired. Check the code on the handheld and try again.'); return; }
    csrf = (await response.json()).csrf; el('pair').hidden = true; el('editor').hidden = false; await refresh(true);
  } catch (_) { status('The handheld could not be reached.'); } finally { el('pairButton').disabled = false; }
};
el('color').oninput = () => draft(el('color').value);
el('color').onchange = () => edit(el('color').value);
el('number').oninput = () => draft(el('number').value);
el('number').onchange = () => { if (el('number').checkValidity()) edit(el('number').value); else status('Choose a number inside the displayed range.'); };
el('text').oninput = () => {
  draft(el('text').value);
  clearTimeout(textTimer);
  const item = field();
  if (!item || busy || reading || revision === null) return;
  typing = {field:item.key,key:draftKey(item),revision:revision,value:el('text').value};
  textTimer = setTimeout(finishTyping,500);
};
el('text').onchange = finishTyping;
el('choice').onchange = () => edit(el('choice').value);
el('lookChoice').onchange = () => {
  const choice = state?.looks?.options.find(choice => choice.value === el('lookChoice').value);
  lookDraft = choice ? {kind:choice.kind,label:choice.label} : null;
  scheduleMemory(); render();
};
el('lookName').oninput = () => { nameDraft = el('lookName').value; scheduleMemory(); renderNaming(busy || reading || otherTab || identityChanged || revision === null || !!state?.trial); };
el('nameLook').onclick = () => {
  const choice = namingChoice(nameDraft,state?.looks);
  if (choice && choice.valid && !choice.full && !el('nameLook').disabled && revision !== null) send(operation('name',choice.key,choice.name));
};
el('useLook').onclick = () => {
  const choice = state?.looks?.options.find(choice => choice.value === el('lookChoice').value);
  if (choice && !el('useLook').disabled && revision !== null) send(operation(choice.kind === 'bundled' ? 'try' : 'look','look',choice.value));
};
el('keepTrial').onclick = () => {
  if (state?.trial && !el('keepTrial').disabled) send(operation('keep','trial',state.trial.id));
};
el('cancelTrial').onclick = () => {
  if (state?.trial && !el('cancelTrial').disabled) send(operation('cancel','trial',state.trial.id));
};
el('family').onchange = el('weight').onchange = () => edit(el('family').value+':'+el('weight').value);
el('noFill').onclick = () => edit('none');
el('resetField').onclick = () => edit(null);
el('match').onclick = () => {
  const item = field(); if (!item || !item.element || busy || revision === null) return;
  if (item.source === 'all') send(operation('set',item.key,item.effective));
  else send(operation('match','all.'+item.property,item.desired === null ? item.effective : item.desired));
};
el('undo').onclick = () => { if (revision !== null) send(operation('undo')); };
el('retry').onclick = () => { if (pending && !busy) send(pending); };
el('draft').onclick = () => { const key = el('draftTarget').value, draft = drafts[key]; if (draft && revision !== null && !busy) send(operation(draft.action,key,draft.value)); };
el('draftTarget').onchange = renderDrafts;
el('refresh').onclick = () => refresh(false);
el('element').onchange = () => {
  if (busy || reading || pending || upload || typing || nativeViews?.navigationBusy) return;
  selection.element = el('element').value; selection.key = ''; render(); scheduleMemory();
  nativeViews?.selectElement(selection.element,true);
};
el('target').onchange = () => selectField(el('target').value);
el('advanced').onchange = () => {
  if (reading) return;
  selection.advanced = el('advanced').checked;
  if (!selection.advanced && ['sizes','brand','icons'].includes(selection.area)) selection.area = 'elements';
  render(); scheduleMemory();
};
document.querySelectorAll('[data-area]').forEach(button => { button.onclick = () => { if (reading) return; selection.area = button.dataset.area; render(); scheduleMemory(); }; });
document.querySelectorAll('[data-screen]').forEach(button => { button.onclick = () => { if (reading) return; selection.screen = button.dataset.screen; showScreens(); scheduleMemory(); }; });
el('pictureTarget').onchange = () => {
  if (busy || reading || otherTab || identityChanged) return;
  selection.picture = el('pictureTarget').value; scheduleMemory(); clearThumbnail(); renderPictures();
};
el('recoveryDownload').onclick = downloadRecoveryCopy;
el('recoveryOpen').onclick = () => {
  if (!canRestoreRecovery()) return;
  if (recoveryHasWork()) el('recoveryStatus').textContent = 'Your unfinished PC work is kept. Finish it before opening a recovery copy.';
  else el('recoveryFile').click();
};
el('recoveryFile').onchange = () => {
  const file = el('recoveryFile').files.length === 1 ? el('recoveryFile').files[0] : null;
  el('recoveryFile').value = ''; openRecoveryCopy(file);
};
window.addEventListener('pagehide',() => { ++recoveryGeneration; retireRecoveryDownload(); });
el('pictureChoose').onclick = () => el('pictureFile').click();
el('pictureFile').onchange = () => {
  const files = el('pictureFile').files;
  if (files.length === 1) choosePicture(files[0]);
  el('pictureFile').value = '';
};
el('pictureBox').ondragover = event => {
  event.preventDefault();
  if (!busy && !reading && !otherTab && !identityChanged && !upload && !orphan && !state?.trial) el('pictureBox').classList.add('dragging');
};
el('pictureBox').ondragleave = () => el('pictureBox').classList.remove('dragging');
el('pictureBox').ondrop = event => {
  event.preventDefault(); el('pictureBox').classList.remove('dragging');
  if (event.dataTransfer.files.length === 1) choosePicture(event.dataTransfer.files[0]);
  else status('Drop one picture at a time. Your current picture is kept.');
};
el('pictureRestore').onclick = () => {
  const item = picture();
  if (item?.restore && revision !== null) send(operation('restore',item.key,item.restore));
};
el('pictureDefault').onclick = () => {
  const item = picture();
  if (item?.own && revision !== null) send(operation('pictureDefault',item.key,null));
};
el('uploadRetry').onclick = () => { if (upload) runPicture(upload); };
el('uploadCancel').onclick = () => stopPicture(false);
el('uploadDiscard').onclick = () => stopPicture(true);
el('uploadNew').onclick = async () => {
  if (!upload?.plan || busy || reading || otherTab || identityChanged || revision === null) return;
  const previous = upload, command = operation('picture',previous.plan.key,null);
  busy = true; render();
  try {
    await request('POST','/theme/picture/cancel',{id:previous.plan.id});
    upload = {...previous,plan:{...previous.plan,id:command.id,revision:command.revision},phase:'recovered',unconfirmed:false,conflict:false,remembered:false,offset:0};
    rememberPicture({version:1,plan:upload.plan,blob:upload.blob}); busy = false; await runPicture(upload);
  } catch (_) { busy = false; render(); status('The earlier upload could not be retired. Your PC picture draft is kept.'); }
};
el('orphanCancel').onclick = async () => {
  if (!orphan || busy || reading || otherTab || identityChanged) return;
  const id = orphan.id; busy = true; render();
  try {
    const response = await request('POST','/theme/picture/cancel',{id:id});
    const reply = await response.json().catch(() => null);
    if (!response.ok && reply?.outcome !== 'alreadySaved') throw new Error();
    await findDeviceUpload(); status('Unfinished upload discarded. The saved device picture is kept.');
  } catch (_) { status('The unfinished upload could not be discarded. Reconnect and retry.'); }
  finally { busy = false; render(); }
};
document.addEventListener('visibilitychange',() => {
  if (!document.hidden && state && !busy && !reading && !typing) refresh(false,true);
});
window.addEventListener('pageshow',event => {
  if (event.persisted && state && !busy && !reading && !typing) refresh(false,true);
});
window.addEventListener('load',async () => {
  if (typeof FontFace === 'undefined') return;
  const fonts = [['Selawik',400,'selawik-regular.ttf'],['Selawik',600,'selawik-semibold.ttf'],['Selawik',700,'selawik-bold.ttf'],['Monoton',400,'monoton.ttf'],['VT323',400,'vt323.ttf']];
  for (const [name,weight,path] of fonts) {
    try { const face = new FontFace(name,'url(/assets/'+path+')',{weight:String(weight)}); await face.load(); document.fonts.add(face); }
    catch (_) { el('fontStatus').hidden = false; el('fontStatus').textContent = 'Some text styling could not load. Using your browser’s fonts.'; }
  }
},{once:true});
request('GET','/state').then(async response => {
  if (!response.ok) throw new Error(); const current = await response.json();
  if (current.paired) { csrf = current.csrf; el('pair').hidden = true; el('editor').hidden = false; await refresh(true); }
}).catch(() => status('The handheld could not be reached.'));
}());
