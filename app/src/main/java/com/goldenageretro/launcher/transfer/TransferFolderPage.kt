/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

/** Folder declaration and bounded live-batch settlement, in the existing paired transfer page's script scope. */
internal object TransferFolderPage1200 {
    const val SCRIPT = """
var missingSelection = null;
function clearMissingSelection() { missingSelection = null; }
function addMissingAction(x) {
  if (!x.batch.intent || !x.missing || !x.missing.length) return;
  var actions = document.createElement('div'); actions.className = 'actions';
  var button = document.createElement('button'); button.type = 'button';
  button.textContent = 'Add missing files';
  button.setAttribute('aria-label', 'Add missing files for ' + x.path);
  button.onclick = function () {
    missingSelection = { owner: x, intent: x.batch.intent, missing: x.missing.slice() };
    el('missingFiles').value = ''; el('missingFiles').click();
  };
  actions.appendChild(button); x.row.appendChild(actions);
  var note = document.createElement('p'); note.className = 'muted';
  note.textContent = 'The files you choose are added to this transfer’s folder.'; x.row.appendChild(note);
  return button;
}
function missingSelectionError(context, text) {
  var x = context.owner;
  if (x.status === 'failed' && x.reason === 'Missing members') {
    var hadFocus = x.row.contains(document.activeElement);
    taskLine(x, text + ' Missing: ' + context.missing.join(', '), 'bad');
    var button = addMissingAction(x); if (hadFocus && button) button.focus();
  }
  el('failures').textContent = text;
}
function selectedMissingPaths(files, missing) {
  var paths = [], seen = new Set();
  for (var i = 0; i < files.length; i++) {
    var relative = files[i].webkitRelativePath || '';
    var supplied = relative || files[i].name;
    var hasRelativePath = relative.indexOf('/') >= 0;
    var matches = hasRelativePath
      ? (missing.indexOf(supplied) >= 0 ? [supplied] : [])
      : missing.filter(function (path) {
          return supplied.indexOf('/') < 0 && path.slice(path.lastIndexOf('/') + 1) === supplied;
        });
    if (matches.length !== 1 || seen.has(matches[0])) return null;
    seen.add(matches[0]); paths.push(matches[0]);
  }
  return paths;
}
el('missingFiles').onchange = function (event) {
  var context = missingSelection; clearMissingSelection();
  var picked = event.target.files;
  if (!context || !picked.length) { event.target.value = ''; return; }
  if (picked.length > context.missing.length || total + picked.length > 60000) {
    event.target.value = '';
    missingSelectionError(context, 'Choose only the missing members, or use Choose a folder for the complete set.');
    return;
  }
  var files = Array.prototype.slice.call(picked); event.target.value = '';
  var x = context.owner;
  if (x.status !== 'failed' || x.reason !== 'Missing members' || x.batch.intent !== context.intent) {
    missingSelectionError(context, 'That transfer changed. Use its Add missing files action again.'); return;
  }
  var paths = selectedMissingPaths(files, context.missing);
  if (!paths) {
    missingSelectionError(context, 'These names cannot be matched to one missing file each. ' +
      'Choose the complete original folder to keep its folders.');
    return;
  }
  unfinished = unfinished.filter(function (item) { return item !== x; });
  failed--; reasons[x.reason]--; x.reason = null; x.status = 'waiting'; waiting.push(x);
  taskLine(x, 'waiting for its missing files', '');
  send(files, { intent: context.intent, paths: paths });
};
el('missingFiles').addEventListener('cancel', clearMissingSelection);
function sourceRow(x) { return { path: x.path, size: x.size, modified: x.modified, sha256: x.hash }; }
function declarationNonce() {
  var bytes = new Uint8Array(16); crypto.getRandomValues(bytes); return hex(bytes);
}
function declarationReply(response) {
  if (!response.ok) throw new Error('Receiving session ended');
  return response.json().then(function (reply) {
    if (reply.refusal) { var error = new Error('Folder not accepted'); error.refusal = reply.refusal; throw error; }
    return reply;
  });
}
function declareBatch(batch) {
  if (!batch.promise) batch.promise = prepareBatch(batch);
  return batch.promise;
}
async function prepareBatch(batch) {
  var next = 0, changed = false, oldIntent = batch.intent;
  async function checkFiles() {
    while (next < batch.files.length) {
      var x = batch.files[next++];
      if (x.size > 256 * 1024 * 1024 * 1024) throw new Error('Unsupported file size');
      if (!x.completed && x.file) {
        var hash = await fileHash(x.file, function (count, size) {
          taskLine(x, 'checking file (' + Math.floor(count * 100 / Math.max(size, 1)) + '%)', '');
        });
        if (x.hash && x.hash !== hash) { changed = true; credit(x, 0); }
        x.hash = hash;
      }
      if (!x.hash) throw new Error('Source identity unavailable');
    }
  }
  await checkFiles();
  if (!batch.nonce || changed || batch.separate) {
    if (batch.nonce) await declarationReply(await json('POST', '/intent', { nonce: batch.nonce, cancel: true }));
    batch.nonce = declarationNonce();
  }
  for (var offset = 0; offset < batch.files.length;) {
    var page = [], bytes = 256;
    while (offset + page.length < batch.files.length && page.length < 2000) {
      var row = sourceRow(batch.files[offset + page.length]), length = new Blob([JSON.stringify(row)]).size + 1;
      if (bytes + length > 256 * 1024) break;
      page.push(row); bytes += length;
    }
    if (!page.length) throw new Error('Declaration row too large');
    var reply = await declarationReply(await json('POST', '/intent', {
      nonce: batch.nonce, count: batch.files.length, offset: offset, files: page
    }));
    if (reply.sealed) break;
    offset += page.length;
  }
  var seal = { nonce: batch.nonce, seal: true, separate: batch.separate };
  if (batch.continueIntent) seal.continueIntent = batch.continueIntent;
  var sealed = await declarationReply(await json('POST', '/intent', seal));
  if (!sealed.sealed || typeof sealed.intent !== 'string' || typeof sealed.destination !== 'string') {
    throw new Error('Folder could not be confirmed');
  }
  batch.intent = sealed.intent; batch.separate = false;
  el('destination').textContent = 'Receiving into ' + sealed.destination;
  if (oldIntent && oldIntent !== batch.intent) batch.files.forEach(function (x) {
    if (x.completed && !x.carrying) { x.carrying = true; x.status = 'queued'; queue.unshift(x); }
  });
}
async function settleDescriptors() {
  settling = true; summary();
  var progress = true;
  while (waiting.length && progress) {
    var pending = waiting; waiting = []; progress = false;
    for (var i = 0; i < pending.length; i++) {
      await publish(pending[i]);
      if (pending[i].status === 'done' || pending[i].status === 'skipped') progress = true;
    }
  }
  var incomplete = waiting; waiting = [];
  incomplete.forEach(function (x) {
    fail(x, 'Missing members', (x.missing && x.missing.length ? 'Missing ' + x.missing.join(', ') :
      'Missing referenced files') + '. Add the missing files to finish this set.');
  });
  settling = false; summary(); pump();
}
"""
}
