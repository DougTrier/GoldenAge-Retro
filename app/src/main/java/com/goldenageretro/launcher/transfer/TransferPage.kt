/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

/**
 * The computer's side of File Transfer (IMP-16.01 to IMP-16.03): a page and its script served by the handheld, with
 * no outside resource, so it works with no internet. It pairs with the code shown on the handheld, sends files or whole
 * folders keeping their folders, two at a time in 8 MiB pieces each checked by SHA-256, resumes from the handheld's
 * verified offset after any interruption, retries a lost connection 3 times (1 s, 4 s, 16 s) and never retries an
 * integrity failure, and shows truthful progress and a final summary.
 */
internal object TransferPage {
    val HTML: String by lazy { resource("/web/transfer.html") }

    val CSS: String by lazy { resource("/web/transfer.css") }

    /** Packaged first-party presentation, with a fixed bound and no user path or fallback markup. */
    internal fun resource(name: String): String = checkNotNull(javaClass.getResourceAsStream(name)).use { input ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var count = input.read(buffer)
        while (count > 0) {
            check(output.size() + count <= 128 * 1024)
            output.write(buffer, 0, count)
            count = input.read(buffer)
        }
        check(count == -1)
        output.toString("UTF-8")
    }

    const val SCRIPT = """(function () {
'use strict';
var csrf = null;
var CHUNK = 8 * 1024 * 1024;
var el = function (id) { return document.getElementById(id); };
function call(method, path, body, headers) {
  var h = headers || {};
  if (csrf) h['X-Goldenage-Csrf'] = csrf;
  return fetch(path, { method: method, body: body, headers: h, credentials: 'same-origin', cache: 'no-store' });
}
function json(method, path, value) {
  return call(method, path, JSON.stringify(value), { 'Content-Type': 'application/json' });
}
var pairedPage = false, activeView = 'send';
var VIEW_WORDS = { send: ['File Transfer', 'Send files from your computer to your handheld.'],
  library: ['Your library', 'Manage your games with the same familiar controls.'],
  accounts: ['Accounts', 'Set up optional services using your computer’s keyboard.'],
  hop: ['The Hop · Network Music', 'Manage encrypted NAS & network share music libraries on your handheld.'],
  keys: ['Stream keys', 'Send a key straight to your handheld’s protected storage.'] };
var tabs = Array.from(document.querySelectorAll('[role="tab"]'));
function selectView(id) {
  if (!Object.prototype.hasOwnProperty.call(VIEW_WORDS, id)) return;
  activeView = id;
  tabs.forEach(function (tab) { var selected = tab.dataset.view === id;
    tab.setAttribute('aria-selected', String(selected)); tab.tabIndex = selected ? 0 : -1;
    el(tab.dataset.view).hidden = !pairedPage || !selected;
  });
  el('pageTitle').textContent = VIEW_WORDS[id][0]; el('pageHelp').textContent = VIEW_WORDS[id][1];
  if (id === 'hop' && pairedPage && typeof loadHopLibraries === 'function') loadHopLibraries();
}
function show(paired) {
  pairedPage = paired; el('pair').hidden = paired; el('toolsNav').hidden = !paired;
  el('workspace').classList.toggle('unpaired', !paired); selectView(activeView);
}
tabs.forEach(function (tab, index) {
  tab.onclick = function () { selectView(tab.dataset.view); };
  tab.onkeydown = function (event) {
    var next = index;
    if (event.key === 'ArrowRight' || event.key === 'ArrowDown') next = (index + 1) % tabs.length;
    else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') next = (index + tabs.length - 1) % tabs.length;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = tabs.length - 1;
    else return;
    event.preventDefault(); selectView(tabs[next].dataset.view); tabs[next].focus();
  };
});
el('chooseFiles').onclick = function () { clearMissingSelection(); el('files').click(); };
el('chooseFolder').onclick = function () { clearMissingSelection(); el('folder').click(); };
// Respect the receiver's four-connection budget: fonts load serially after initial page assets finish.
window.addEventListener('load', async function () {
  if (typeof FontFace === 'undefined') return;
  var css = getComputedStyle(document.documentElement);
  var families = ['--body-family', '--title-family', '--brand-family'].map(function (key) {
    return css.getPropertyValue(key);
  }).join(' ');
  var fonts = [['Selawik', 400, '/assets/selawik-regular.ttf'],
    ['Selawik', 600, '/assets/selawik-semibold.ttf'], ['Selawik', 700, '/assets/selawik-bold.ttf'],
    ['Monoton', 400, '/assets/monoton.ttf'], ['VT323', 400, '/assets/vt323.ttf']];
  for (var index = 0; index < fonts.length; index++) {
    var spec = fonts[index];
    if (families.indexOf(spec[0]) < 0) continue;
    try {
      var face = new FontFace(spec[0], 'url(' + spec[2] + ')', { weight: String(spec[1]) });
      await face.load(); document.fonts.add(face);
    } catch (_) {
      el('fontStatus').textContent = 'Some text styling could not load. Using your browser’s fonts.';
      el('fontStatus').hidden = false;
    }
  }
}, { once: true });
// A stream key (IMP-24.07): sent once, never shown back, cleared from the page once kept (INV-767, INV-EX-01, INV-EX-10).
var streamRev = 0, streamReq = 0;
function keyStatus(text, cls) { el('keyStatus').textContent = text; el('keyStatus').className = cls || ''; }
function resetStreamSecret() { el('streamKey').value = ''; el('streamKey').type = 'password'; el('showKey').textContent = 'Show'; }
el('service').onchange = function () {
  streamRev++; streamReq++; el('sendKey').disabled = false;
  resetStreamSecret(); el('server').value = ''; keyStatus('');
  var own = el('service').value === 'Kick' || el('service').value === 'Custom';
  el('server').hidden = !own;
};
el('server').oninput = function () { streamRev++; streamReq++; el('sendKey').disabled = false; resetStreamSecret(); };
el('streamKey').oninput = function () { streamRev++; streamReq++; el('sendKey').disabled = false; };
el('showKey').onclick = function () {
  var hidden = el('streamKey').type === 'password';
  el('streamKey').type = hidden ? 'text' : 'password'; el('showKey').textContent = hidden ? 'Hide' : 'Show';
};
var KEY_WORDS = {
  service: 'Choose a service.', server: 'Enter the service\'s rtmps:// server address.',
  key: 'That does not look like a stream key. Paste the key alone, with no spaces.',
  full: 'The handheld already has the most stream destinations it keeps. Remove one in Recordings first.',
  ambiguous: 'More than one saved destination matches this service on the handheld. Remove the extra one in Recordings first so the right key is replaced.',
  vault: 'The handheld could not keep the key. Try again.', request: 'Try again.',
  keyleft: 'The handheld could not keep the destination, and could not remove its key yet. ' +
    'It tries again to remove it the next time a destination is added or removed.',
  keypending: 'The handheld could not read its list of keys waiting to be removed, or it is full, so nothing ' +
    'was kept. Removing a destination on the handheld lets it try those keys again.',
  keyunconfirmed: 'The handheld could not confirm the destination was kept. Check Recordings on the handheld; ' +
    'if it is not there, add it again. Its key is removed the next time a destination is added or removed.'
};
el('sendKey').onclick = function () {
  var rev = streamRev, req = ++streamReq;
  var value = { service: el('service').value, server: el('server').value, key: el('streamKey').value };
  if (!value.key.trim()) { keyStatus('Paste a stream key first.', 'bad'); return; }
  el('sendKey').disabled = true;
  json('POST', '/stream-key', value).then(function (r) {
    return r.json().then(function (o) {
      if (rev !== streamRev) return;
      if (o.added || o.replaced) {
        resetStreamSecret();
        keyStatus(o.added ? 'Kept: ' + o.added + ' was added. Choose it in Recordings on your handheld before going live.' : 'Kept: the ' + o.replaced + ' key was replaced.', 'ok');
      } else keyStatus(KEY_WORDS[o.refused] || 'Not kept. Try again.', 'bad');
    });
  }, function () { if (rev === streamRev) keyStatus('The handheld could not be reached. Check that receiving is still open.', 'bad'); })
    .finally(function () { if (req === streamReq) el('sendKey').disabled = false; });
};
// An account (IMP-32.21): checked with its service on the handheld, never shown back, cleared once kept (INV-795, INV-EX-03, INV-EX-04, INV-EX-10).
var ACCOUNTS = {
  retroachievements: { user: 'Username', second: 'Web API key', help: 'Your web API key is on the Settings page of your retroachievements.org account.' },
  screenscraper: { user: 'Username', second: 'Password', help: 'Your ScreenScraper username and password.' },
  steamgriddb: { user: null, second: 'SteamGridDB API key', help: 'Make a free account on SteamGridDB and copy the API key from your preferences.' },
  thegamesdb: { user: null, second: 'TheGamesDB API key', help: 'Ask for a free API key on the TheGamesDB site.' },
  igdb: { user: 'Twitch client ID', second: 'Twitch client secret', help: 'Register an application at dev.twitch.tv, then paste its client ID and a client secret.' },
  nas: { user: 'Username', second: 'Password', share: true, help: 'Type the server’s address and the username and password you use for it on your computer, then Browse. Open a share and its folders, then Use this folder: it is added to Game folders on the handheld. It needs SMB 3 with encryption, which most NAS boxes have.' }
};
var accountRev = 0, accountReq = 0, nasBrowseRev = 0, nasBrowseHost = '', nasUseReq = 0;
var nasPath = [], nasSavedShare = null;
function accountStatus(text, cls) { el('accountStatus').textContent = text; el('accountStatus').className = cls || ''; }
function hideAccountSecret() { el('accountSecret').type = 'password'; el('showSecret').textContent = 'Show'; }
function invalidateNasBrowse() {
  nasBrowseRev++; nasUseReq++; nasPath = []; nasBrowseHost = ''; nasSavedShare = null;
  el('findShares').disabled = false;
  el('nasBrowser').hidden = true; el('nasUse').hidden = true; el('nasUse').disabled = true;
  el('nasWhere').textContent = '';
  var list = el('nasFolders'); while (list.firstChild) list.removeChild(list.firstChild);
}
function accountFields() {
  var a = ACCOUNTS[el('account').value];
  el('accountUser').hidden = !a.user;
  ['accountHost', 'accountDomain', 'findShares'].forEach(function (id) { el(id).hidden = !a.share; });
  el('sendAccount').hidden = !!a.share; el('nasBrowser').hidden = true;
  if (a.user) { el('accountUser').placeholder = a.user; el('accountUser').setAttribute('aria-label', a.user); }
  el('accountSecret').placeholder = a.second; el('accountSecret').setAttribute('aria-label', a.second);
  el('accountHelp').textContent = a.help;
}
function clearAccount() {
  el('accountSecret').value = '';
  ['accountUser', 'accountHost', 'accountDomain'].forEach(function (id) { el(id).value = ''; });
  hideAccountSecret();
}
el('account').onchange = function () { accountRev++; accountReq++; el('sendAccount').disabled = false; el('findShares').disabled = false; invalidateNasBrowse(); clearAccount(); accountStatus(''); accountFields(); };
el('accountUser').oninput = function () {
  accountRev++; accountReq++; el('sendAccount').disabled = false;
  el('accountSecret').value = ''; hideAccountSecret();
  if (el('account').value === 'nas') invalidateNasBrowse();
};
el('accountSecret').oninput = function () {
  accountRev++; accountReq++; el('sendAccount').disabled = false;
  if (el('account').value === 'nas') invalidateNasBrowse();
};
el('accountHost').oninput = function () {
  accountRev++; accountReq++; el('sendAccount').disabled = false;
  el('accountSecret').value = ''; hideAccountSecret();
  invalidateNasBrowse();
};
el('accountDomain').oninput = function () {
  accountRev++; accountReq++; el('sendAccount').disabled = false;
  invalidateNasBrowse();
};
accountFields();
el('showSecret').onclick = function () {
  var hidden = el('accountSecret').type === 'password';
  el('accountSecret').type = hidden ? 'text' : 'password'; el('showSecret').textContent = hidden ? 'Hide' : 'Show';
};
var ACCOUNT_WORDS = {
  entry: 'That does not look right. Check what you pasted, with nothing extra around it.',
  wrong: 'The service did not accept that. Check the name and the key or password.',
  unreachable: 'The handheld could not reach the service. Check its internet and try again.',
  busy: 'The handheld is busy with the library. Try again in a moment.',
  vault: 'The handheld could not keep it. Try again.', account: 'Choose an account.', request: 'Try again.',
  signin: 'The share did not accept that username and password.',
  noshare: 'The server has no share by that name, or this user cannot open it. Leave the share empty to choose from its shares on the handheld.',
  nofolder: 'The share is there, but that folder is not. Check the path, or give only the share.',
  noencryption: 'The server does not offer SMB 3 with encryption. Turn on SMB 3 in the NAS settings and try again.',
  notlocal: 'That server is not on your own network. Goldenage opens shares on your home network only.',
  nasfull: '32 network shares are kept already, the most there can be. Forget one on the handheld to add another.',
  naskeyleft: 'The share could not be kept, and its sign-in could not be removed yet. ' +
    'The handheld tries again to remove it the next time a share is added or forgotten.',
  naspending: 'The handheld could not read its list of sign-ins waiting to be removed, or it is full, so ' +
    'nothing was kept. Forgetting a share on the handheld lets it try those sign-ins again.',
  nasunconfirmed: 'The handheld could not confirm its list of network shares was saved. Check the share on the ' +
    'handheld; if it is not right, add it again.',
  nasdomain: 'The new sign-in is kept and used, but the handheld\'s list of shares still shows the earlier ' +
    'domain. Add the share again to update it.',
  naslist: 'The handheld could not read its list of network shares, so nothing was added and ' +
    'nothing in it was changed.',
  nasunreachable: 'The handheld could not reach that server. Check the name or address, and that both are on the same network.'
};
// Browse (INV-825): the handheld signs in, lists the server's shares, then a share's folders; nothing is kept until
// Use this folder. Names from the server are shown as text only, never as markup.
function nasLogin(extra) {
  var v = { account: 'nas', host: el('accountHost').value, user: el('accountUser').value, domain: el('accountDomain').value,
    secret: el('accountSecret').value };
  for (var k in extra) v[k] = extra[k];
  return v;
}
function nasShow(path, folders, hostSnapshot) {
  nasPath = path; nasBrowseHost = hostSnapshot; nasSavedShare = null;
  el('nasBrowser').hidden = false;
  el('nasWhere').textContent = '\\\\' + hostSnapshot + (path.length ? '\\' + path.join('\\') : '');
  el('nasUp').hidden = path.length === 0; el('nasUse').hidden = path.length === 0; el('nasUse').disabled = path.length === 0;
  var list = el('nasFolders');
  while (list.firstChild) list.removeChild(list.firstChild);
  folders.forEach(function (name) {
    var item = document.createElement('li'), open = document.createElement('button');
    open.type = 'button'; open.textContent = name;
    open.onclick = function () { nasBrowse(path.concat([name])); };
    item.appendChild(open); list.appendChild(item);
  });
  if (!folders.length) accountStatus(path.length ? 'No folders here. Use this folder, or go Up.' : 'The server has no shares this user can open.', path.length ? '' : 'bad');
  else accountStatus(path.length ? 'Open a folder, or Use this folder.' : 'Choose a share.', 'ok');
}
function nasBrowse(path) {
  var v = nasLogin({ find: true, path: path.join('/') });
  if (!v.host.trim() || !v.user.trim() || !v.secret) { accountStatus('Fill in the server, username and password first.', 'bad'); return; }
  var rev = ++nasBrowseRev, acctRev = accountRev, hostSnapshot = v.host.trim();
  el('findShares').disabled = true; accountStatus(path.length ? 'Opening...' : 'Signing in to the server...');
  json('POST', '/account', v).then(function (r) {
    return r.json().then(function (o) {
      if (rev !== nasBrowseRev || acctRev !== accountRev) return;
      if (o.folders) nasShow(path, o.folders, hostSnapshot);
      else accountStatus(ACCOUNT_WORDS[o.refused] || 'Not found. Try again.', 'bad');
    });
  }, function () { if (rev === nasBrowseRev && acctRev === accountRev) accountStatus('The handheld could not be reached. Check that receiving is still open.', 'bad'); })
    .finally(function () { if (rev === nasBrowseRev) el('findShares').disabled = false; });
}
el('findShares').onclick = function () { nasBrowse([]); };
el('nasUp').onclick = function () { nasBrowse(nasPath.slice(0, -1)); };
el('nasUse').onclick = function () {
  if (!nasPath.length || !nasBrowseHost || el('accountHost').value.trim() !== nasBrowseHost) {
    accountStatus('Browse this server first before choosing a folder.', 'bad'); return;
  }
  var rev = accountRev, browseRev = nasBrowseRev, req = ++nasUseReq;
  var payload = nasSavedShare
    ? { account: 'nas', attachOnly: true, shareId: nasSavedShare.shareId, folder: nasSavedShare.folder }
    : nasLogin({ share: nasPath.join('/'), use: true });
  el('nasUse').disabled = true;
  accountStatus(nasSavedShare ? 'Adding folder to Game folders...' : 'Signing in to the share...');
  json('POST', '/account', payload).then(function (r) {
    return r.json().then(function (o) {
      if (rev !== accountRev || browseRev !== nasBrowseRev) return;
      if (o.kept) {
        if (o.folderOutcome === 'scan_running' || o.folderOutcome === 'failed') {
          el('accountSecret').value = ''; hideAccountSecret();
          if (o.shareId) nasSavedShare = { shareId: o.shareId, folder: o.shareFolder || '' };
          accountStatus(o.folderOutcome === 'scan_running'
            ? 'Sign-in kept for ' + o.kept + ', but the folder was not added because a library scan is running. Wait for the scan to finish, then click Use this folder again.'
            : 'Sign-in kept for ' + o.kept + ', but the folder could not be added to Game folders. Click Use this folder again to retry, or add it on the handheld.', 'bad');
        } else {
          clearAccount(); invalidateNasBrowse();
          accountStatus('Kept: ' + o.kept + '.', 'ok');
        }
      } else accountStatus(ACCOUNT_WORDS[o.refused] || 'Not kept. Try again.', 'bad');
    });
  }, function () { if (rev === accountRev && browseRev === nasBrowseRev) accountStatus('The handheld could not be reached. Check that receiving is still open.', 'bad'); })
    .finally(function () { if (req === nasUseReq) el('nasUse').disabled = nasPath.length === 0; });
};
el('sendAccount').onclick = function () {
  var a = ACCOUNTS[el('account').value];
  var rev = accountRev, req = ++accountReq;
  var value = { account: el('account').value, user: a.user ? el('accountUser').value : '', secret: el('accountSecret').value };
  if (a.share) { el('findShares').onclick(); return; } // A network share is added from Browse, Use this folder.
  if ((a.user && !value.user.trim()) || !value.secret.trim()) { accountStatus('Fill in both boxes first.', 'bad'); return; }
  el('sendAccount').disabled = true; accountStatus('Checking with the service...');
  json('POST', '/account', value).then(function (r) {
    return r.json().then(function (o) {
      if (rev !== accountRev) return;
      if (o.kept) {
        clearAccount();
        accountStatus('Kept: ' + o.kept + ' is signed in on the handheld.', 'ok');
      } else accountStatus(ACCOUNT_WORDS[o.refused] || 'Not kept. Try again.', 'bad');
    });
  }, function () { if (rev === accountRev) accountStatus('The handheld could not be reached. Check that receiving is still open.', 'bad'); })
    .finally(function () { if (req === accountReq) el('sendAccount').disabled = false; });
};
// The Hop Network Music Libraries (INV-HOP-NET-001, INV-HOP-NET-008, INV-HOP-NET-011, INV-FA-13, INV-5D-07): paired + CSRF only, zero credential echo.
var hopBrowsePath = [], hopBrowseProfileId = '', hopBrowseMinDepth = 0, hopBusy = false;
var hopBrowseRev = 0, hopBrowseState = null, hopFormRev = 0, hopTestReq = 0, hopListReq = 0;
function hopMsg(t, cls) { var e = el('hopStatus'); if (e) { e.textContent = t; e.className = cls || ''; } }
function hopClearForm() {
  ['hopSecret', 'hopHost', 'hopShare', 'hopSubfolder', 'hopUser', 'hopDomain', 'hopName'].forEach(function (id) {
    if (el(id)) el(id).value = '';
  });
}
function hopResetBrowser() {
  hopBrowseRev++; hopBrowseState = null; hopBrowsePath = []; hopBrowseProfileId = ''; hopBrowseMinDepth = 0;
  if (el('hopBrowser')) el('hopBrowser').hidden = true;
  if (el('hopUseFolder')) { el('hopUseFolder').hidden = true; el('hopUseFolder').disabled = true; }
  if (el('hopWhere')) el('hopWhere').textContent = '';
  var ul = el('hopFolders'); if (ul) while (ul.firstChild) ul.removeChild(ul.firstChild);
}
function hopSetBusy(v) {
  hopBusy = v;
  ['hopTest', 'hopBrowse', 'hopSave'].forEach(function (id) {
    if (el(id)) el(id).disabled = v;
  });
  if (el('hopUseFolder')) el('hopUseFolder').disabled = v || !hopBrowseState || !hopBrowseState.path.length;
}
function hopParseJson(r) {
  return r.json().catch(function () { return {}; }).then(function (o) {
    if (!r.ok && !o.message) o.message = 'Request failed (HTTP ' + r.status + ').';
    return o;
  });
}
function hopPost(payload, onDone, onError) {
  if (hopBusy) return Promise.resolve({});
  hopSetBusy(true);
  return json('POST', '/hop-library', payload)
    .then(hopParseJson)
    .then(function (o) { if (onDone) onDone(o); return o; })
    .catch(function () { if (onError) onError(); hopMsg('Could not reach handheld. Check that Local Hub is open.', 'bad'); })
    .finally(function () { hopSetBusy(false); });
}
function hopShowDirs(state, folders) {
  hopBrowseState = state;
  hopBrowsePath = state.path.slice();
  hopBrowseProfileId = state.profileId;
  hopBrowseMinDepth = state.minDepth;
  el('hopBrowser').hidden = false;
  el('hopWhere').textContent = (state.profileId ? 'Saved server / ' : state.host + ' / ') + state.path.join('/');
  el('hopUp').hidden = state.path.length <= state.minDepth;
  el('hopUseFolder').hidden = state.path.length === 0;
  el('hopUseFolder').disabled = state.path.length === 0;
  var ul = el('hopFolders'); while (ul.firstChild) ul.removeChild(ul.firstChild);
  folders.forEach(function (name) {
    var li = document.createElement('li'), b = document.createElement('button');
    b.type = 'button'; b.textContent = name;
    b.onclick = function () { hopDoBrowse(state.path.concat([name]), state.profileId, state.minDepth); };
    li.appendChild(b); ul.appendChild(li);
  });
}
function hopDoBrowse(path, profileId, minDepth) {
  var targetProfileId = profileId || '';
  var targetMinDepth = typeof minDepth === 'number' ? minDepth : 0;
  var targetHost = el('hopHost') ? el('hopHost').value.trim() : '';
  var targetPath = path.slice();
  hopResetBrowser();
  var rev = ++hopBrowseRev;
  var payload = targetProfileId
    ? { action: 'browse', profileId: targetProfileId, share: targetPath[0] || '', subfolder: targetPath.slice(1).join('/') }
    : { action: 'browse', host: el('hopHost').value, path: targetPath.join('/'), user: el('hopUser').value, domain: el('hopDomain').value, secret: el('hopSecret').value };
  hopMsg('Browsing via encrypted SMB 3.1.1...');
  hopPost(payload, function (o) {
    if (rev !== hopBrowseRev) return;
    if (o.folders) {
      hopShowDirs({ profileId: targetProfileId, host: targetHost, path: targetPath, minDepth: targetMinDepth, endpointFingerprint: o.endpointFingerprint || '' }, o.folders);
      hopMsg('Select a folder or click Use This Folder.', 'ok');
    } else {
      hopResetBrowser();
      hopMsg(o.message || 'Could not browse.', 'bad');
    }
  }, function () { if (rev === hopBrowseRev) hopResetBrowser(); });
}
['hopHost', 'hopUser', 'hopDomain', 'hopSecret', 'hopName', 'hopShare', 'hopSubfolder', 'hopKind'].forEach(function (id) {
  if (el(id)) {
    var onEdit = function () {
      hopFormRev++;
      if ((id === 'hopHost' || id === 'hopUser') && el('hopSecret')) el('hopSecret').value = '';
      if (id === 'hopHost' || id === 'hopUser' || id === 'hopDomain' || id === 'hopSecret') {
        if (!hopBrowseState || !hopBrowseState.profileId) hopResetBrowser();
      }
    };
    el(id).oninput = onEdit;
    if (id === 'hopKind') el(id).onchange = onEdit;
  }
});
function loadHopLibraries() {
  if (!el('hopList')) return;
  var req = ++hopListReq;
  call('GET', '/hop-libraries').then(hopParseJson).then(function (o) {
    if (req !== hopListReq) return;
    var ul = el('hopList'); while (ul.firstChild) ul.removeChild(ul.firstChild);
    var profiles = o.profiles || [], roots = o.roots || [];
    var profileIds = {};
    profiles.forEach(function (p) { profileIds[p.id] = true; });
    var orphans = roots.filter(function (r) { return !profileIds[r.profileId]; });
    if (orphans.length) {
      var orphanLi = document.createElement('li');
      var heading = document.createElement('strong');
      heading.textContent = 'Orphaned Folder References (' + orphans.length + ') — parent server removed: ';
      orphanLi.appendChild(heading);
      orphans.forEach(function (r) {
        var row = document.createElement('div');
        row.textContent = '↳ ' + r.displayName + ' (\\' + r.share + (r.subfolder ? '\\' + r.subfolder : '') + ') ';
        var delO = document.createElement('button'); delO.type = 'button'; delO.textContent = 'Remove Folder';
        delO.onclick = function () { hopPost({ action: 'remove_root', rootId: r.id }, function () { loadHopLibraries(); }); };
        row.appendChild(delO);
        orphanLi.appendChild(row);
      });
      ul.appendChild(orphanLi);
    }
    if (!profiles.length) {
      if (!orphans.length) {
        var empty = document.createElement('li');
        empty.textContent = 'No network music servers saved yet.';
        ul.appendChild(empty);
      }
      return;
    }
    profiles.forEach(function (p) {
      var li = document.createElement('li');
      var title = document.createElement('strong');
      title.textContent = p.displayName + ' (' + p.host + ' · ' + p.sourceKind + ' · ' + p.availability + ') ';
      li.appendChild(title);
      var addF = document.createElement('button'); addF.type = 'button'; addF.textContent = '+ Add Folder';
      addF.onclick = function () { hopDoBrowse(p.boundShare ? [p.boundShare] : [], p.id, p.boundShare ? 1 : 0); };
      var togP = document.createElement('button'); togP.type = 'button'; togP.textContent = p.enabled ? 'Disconnect' : 'Reconnect';
      togP.onclick = function () {
        hopPost({ action: 'update_profile', profileId: p.id, enabled: !p.enabled }, function (res) {
          if (!res.ok) hopMsg(res.message || 'Update failed.', 'bad');
          loadHopLibraries();
        });
      };
      var remP = document.createElement('button'); remP.type = 'button'; remP.textContent = 'Remove Server';
      remP.onclick = function () {
        hopPost({ action: 'remove_profile', profileId: p.id, forgetCredentials: true }, function (res) {
          hopMsg(res.message || (res.ok ? 'Server removed.' : 'Remove failed.'), res.ok ? 'ok' : 'bad');
          loadHopLibraries();
        });
      };
      li.appendChild(addF); li.appendChild(togP); li.appendChild(remP);
      roots.filter(function (r) { return r.profileId === p.id; }).forEach(function (r) {
        var row = document.createElement('div');
        var partialTag = r.truncated ? ' · PARTIAL (select narrower subfolders)' : '';
        row.textContent = '↳ ' + r.displayName + ' (\\' + r.share + (r.subfolder ? '\\' + r.subfolder : '') + ' · ' + r.trackCount + ' tracks' + partialTag + ') ';
        var togR = document.createElement('button'); togR.type = 'button'; togR.textContent = r.enabled ? 'Disable' : 'Enable';
        togR.onclick = function () { hopPost({ action: 'update_root', rootId: r.id, enabled: !r.enabled }, function () { loadHopLibraries(); }); };
        var scanR = document.createElement('button'); scanR.type = 'button'; scanR.textContent = r.scanning ? 'Cancel' : 'Rescan';
        scanR.onclick = function () {
          hopPost({ action: r.scanning ? 'cancel_scan' : 'rescan_root', rootId: r.id }, function (res) {
            if (res && res.message) hopMsg(res.message, res.ok ? 'ok' : 'bad');
            loadHopLibraries();
          });
        };
        var delR = document.createElement('button'); delR.type = 'button'; delR.textContent = 'Remove Folder';
        delR.onclick = function () { hopPost({ action: 'remove_root', rootId: r.id }, function () { loadHopLibraries(); }); };
        row.appendChild(togR); row.appendChild(scanR); row.appendChild(delR);
        li.appendChild(row);
      });
      ul.appendChild(li);
    });
  }).catch(function () { if (req === hopListReq) hopMsg('Could not refresh network music libraries.', 'bad'); });
}
if (el('hopTest')) el('hopTest').onclick = function () {
  var reqRev = hopFormRev, reqId = ++hopTestReq;
  hopMsg('Testing SMB 3.1.1 connection...');
  hopPost({ action: 'test', host: el('hopHost').value, share: el('hopShare').value, subfolder: el('hopSubfolder').value, user: el('hopUser').value, domain: el('hopDomain').value, secret: el('hopSecret').value }, function (o) {
    if (reqId !== hopTestReq || reqRev !== hopFormRev) return;
    hopMsg(o.ok ? 'Connected! (' + o.count + ' entries found)' : (o.message || 'Connection failed.'), o.ok ? 'ok' : 'bad');
  });
};
if (el('hopBrowse')) el('hopBrowse').onclick = function () { hopDoBrowse([], '', 0); };
if (el('hopUp')) el('hopUp').onclick = function () {
  if (!hopBrowseState || hopBrowseState.path.length <= hopBrowseState.minDepth) return;
  hopDoBrowse(hopBrowseState.path.slice(0, -1), hopBrowseState.profileId, hopBrowseState.minDepth);
};
if (el('hopUseFolder')) el('hopUseFolder').onclick = function () {
  if (!hopBrowseState || !hopBrowseState.path.length) {
    hopMsg('Browse a server first before choosing a folder.', 'bad');
    return;
  }
  var active = hopBrowseState;
  if (active.profileId) {
    hopPost({ action: 'add_root', profileId: active.profileId, share: active.path[0], subfolder: active.path.slice(1).join('/'), recursive: true, endpointFingerprint: active.endpointFingerprint || '' }, function (o) {
      hopResetBrowser();
      hopMsg(o.message || (o.ok ? 'Folder added.' : 'Failed.'), o.ok ? 'ok' : 'bad');
      loadHopLibraries();
    });
  } else {
    el('hopShare').value = active.path[0] || ''; el('hopSubfolder').value = active.path.slice(1).join('/'); hopResetBrowser(); hopMsg('Selected folder ready to save.', 'ok');
  }
};
if (el('hopSave')) el('hopSave').onclick = function () {
  var reqRev = hopFormRev;
  var savedLabel = (el('hopName') && el('hopName').value.trim()) || (el('hopHost') && el('hopHost').value.trim()) || 'Server';
  hopMsg('Authenticating & saving to Vault...');
  hopPost({ action: 'save_profile', displayName: el('hopName').value, host: el('hopHost').value, share: el('hopShare').value, subfolder: el('hopSubfolder').value, user: el('hopUser').value, domain: el('hopDomain').value, secret: el('hopSecret').value, sourceKind: el('hopKind').value }, function (o) {
    if (o.ok) {
      if (reqRev === hopFormRev) {
        hopClearForm();
        hopResetBrowser();
        var msg = o.message || (o.rootId ? 'Saved! Scanning network music folder...' : 'Server profile saved. Select Add Folder below to choose a music folder and start scanning.');
        hopMsg(msg, 'ok');
      } else {
        hopMsg('Saved ' + savedLabel + '. Your newer draft was kept.', 'ok');
      }
      loadHopLibraries();
    } else if (reqRev === hopFormRev) {
      hopMsg(o.message || 'Could not save.', 'bad');
    }
  });
};
if (el('hopRefresh')) el('hopRefresh').onclick = loadHopLibraries;
fetch('/state', { credentials: 'same-origin', cache: 'no-store' }).then(function (r) { return r.json(); }).then(function (s) {
  csrf = s.csrf; show(s.paired);
});
el('pairButton').onclick = function () {
  json('POST', '/pair', { code: el('code').value.trim(), remember: el('remember').checked, name: el('name').value })
    .then(function (r) {
      if (r.status === 423) { el('pairStatus').textContent = 'Too many wrong codes. On the handheld, stop receiving and start it again for a new code.'; return; }
      if (r.status === 429) { el('pairStatus').textContent = 'Too many tries in a row. Wait a few seconds, then try again.'; return; }
      if (!r.ok) { el('pairStatus').textContent = 'That code did not match. Check the handheld and try again.'; return; }
      return r.json().then(function (o) { csrf = o.csrf; show(true); });
    });
};
function selected(e) { clearMissingSelection(); send(e.target.files); e.target.value = ''; }
el('files').onchange = selected;
el('folder').onchange = selected;
var queue = [], unfinished = [], waiting = [], reasons = {}, overflow = false, settling = false;
var done = 0, failed = 0, skipped = 0, total = 0, totalBytes = 0, sentBytes = 0, running = 0;
function summary() {
  el('summary').textContent = 'Done ' + done + ', skipped ' + skipped + ', failed ' + failed + ' of ' + total + '.';
  el('bar').max = Math.max(totalBytes, 1); el('bar').value = sentBytes;
  el('retry').hidden = failed === 0; el('retry').disabled = running !== 0 || queue.length !== 0 || settling;
  el('retry').textContent = 'Retry unfinished (' + failed + ')';
  el('failures').textContent = Object.keys(reasons).filter(function (key) { return reasons[key] > 0; })
    .map(function (key) { return key + ': ' + reasons[key]; }).join('; ');
}
function line(name, text, cls) {
  var li = document.createElement('li'); li.textContent = name + ': ' + text; if (cls) li.className = cls;
  el('list').appendChild(li); return li;
}
function taskLine(x, text, cls) {
  if (!x.row) x.row = line(x.path, '', '');
  x.row.textContent = x.path + ': ' + text; x.row.className = cls || '';
}
function credit(x, offset) {
  sentBytes += offset - (x.credited || 0); x.credited = offset;
}
function fail(x, reason, text) {
  if (x.status === 'failed') return;
  if (x.completed === 'done') done--; else if (x.completed === 'skipped') skipped--;
  x.completed = null; x.carrying = false;
  x.status = 'failed'; x.reason = reason; failed++; unfinished.push(x);
  reasons[reason] = (reasons[reason] || 0) + 1; taskLine(x, text, 'bad');
  if (reason === 'Missing members') addMissingAction(x);
  summary();
}
function finish(x, already) {
  x.status = x.completed || (already ? 'skipped' : 'done'); x.file = null; x.carrying = false;
  if (!x.completed) { if (already) skipped++; else done++; }
  x.completed = x.status;
  credit(x, x.size); taskLine(x, already ? 'already received' : 'received', 'ok'); summary();
}
function send(files, continuation) {
  var batch = { files: [], promise: null, nonce: null, intent: null, separate: false,
    continueIntent: continuation ? continuation.intent : null };
  Array.prototype.forEach.call(files, function (f, index) {
    if (total >= 60000) {
      if (!overflow) { overflow = true; line('Batch', '60000 files selected; open a new page for more files', 'bad'); }
      return;
    }
    var x = { file: f, path: continuation ? continuation.paths[index] : (f.webkitRelativePath || f.name), size: f.size,
      modified: f.lastModified, status: 'queued', credited: 0, batch: batch };
    batch.files.push(x); queue.push(x);
    total++; totalBytes += f.size;
  });
  summary(); pump();
}
el('retry').onclick = function () {
  if (running || queue.length || settling || !unfinished.length) return;
  var retry = unfinished; unfinished = [];
  retry.forEach(function (x) {
    failed--; reasons[x.reason]--; x.reason = null; x.status = 'queued'; queue.push(x);
    x.batch.promise = null;
  });
  summary(); pump();
};
function validOffset(offset, size) { return Number.isSafeInteger(offset) && offset >= 0 && offset <= size; }
function refused(x, refusal) {
  if (refusal === 'NoRoom') fail(x, 'No room', 'free some space on the handheld, then Retry unfinished');
  else if (refusal === 'UnverifiedSource') fail(x, 'Source', 'choose this file again so its contents can be checked');
  else if (refusal === 'Unwritable') fail(x, "Couldn't save", 'check destination access, then Retry unfinished');
  else if (refusal === 'NameConflict' || refusal === 'Ambiguous') {
    if (x.batch.continueIntent) fail(x, 'Folder conflict',
      'this set is unchanged; use Choose a folder for a complete, separate transfer');
    else {
      x.batch.separate = true;
      fail(x, 'Folder conflict', 'existing files are preserved; Retry unfinished will use a separate folder');
    }
  }
  else if (refusal === 'HistoryUnavailable') fail(x, 'Receiving history',
    'history could not be read; check handheld storage, then Retry unfinished');
  else fail(x, 'Not accepted', 'check the file name, size and receiving session, then Retry unfinished');
}
async function prepare(x) {
  x.status = 'checking';
  if (x.size > 256 * 1024 * 1024 * 1024) {
    fail(x, 'Size', 'file is larger than this receiver supports'); return;
  }
  taskLine(x, 'checking file...', '');
  try {
    await declareBatch(x.batch);
    var response = await json('POST', '/plan', {
      intent: x.batch.intent, files: [sourceRow(x)]
    });
    if (!response.ok) throw new Error('Receiving session ended');
    var result = await response.json(), planned = result.files[0];
    if (!planned.id) { refused(x, planned.refusal); return; }
    if (planned.state === 'Published') { finish(x, true); return; }
    if (!validOffset(planned.offset, x.size)) {
      fail(x, 'Position', 'saved position could not be checked; Retry unfinished'); return;
    }
    x.id = planned.id; x.offset = planned.offset; credit(x, x.offset); x.status = 'uploading';
    if (!x.file && x.offset !== x.size) {
      fail(x, 'Source', 'the completed copy could not be verified; choose this file again'); return;
    }
    taskLine(x, x.offset ? 'continuing from the verified saved part' : planned.reason ?
      'starting again: the source or saved copy could not be matched' : 'sending...', '');
    summary(); await upload(x);
  } catch (error) {
    if (error.refusal) refused(x, error.refusal);
    else fail(x, 'Read or connection', 'could not read or connect; check receiving is open, then Retry unfinished');
  }
}
function pump() {
  while (running < 2 && queue.length) {
    running++;
    prepare(queue.shift()).then(function () { running--; summary(); pump(); });
  }
  if (!running && !queue.length && waiting.length && !settling) settleDescriptors();
}
""" + "\n" + TransferFolderPage1200.SCRIPT + "\n" + """
async function fileHash(file, progress) {
  var digest = new SHA256State(), offset = 0, lastContact = Date.now();
  while (offset < file.size) {
    var end = Math.min(offset + CHUNK, file.size);
    var bytes = await file.slice(offset, end).arrayBuffer();
    digest.update(new Uint8Array(bytes)); bytes = null;
    offset = end; progress(offset, file.size);
    if (Date.now() - lastContact >= 30000) {
      lastContact = Date.now();
      var response = await call('GET', '/progress');
      if (!response.ok) throw new Error('Receiving session ended');
    }
  }
  return hex(digest.finish());
}
function wait(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
async function upload(x) {
  var conflicts = 0, tries = 0;
  while (x.offset < x.size) {
    var end = Math.min(x.offset + CHUNK, x.size), buffer, digest;
    try { buffer = await x.file.slice(x.offset, end).arrayBuffer(); digest = await sha256(buffer); }
    catch (error) { buffer = null; fail(x, 'Source', 'could not read the file; choose it again'); return; }
    var response, result;
    try {
      response = await call('PUT', '/chunk?id=' + x.id + '&offset=' + x.offset, buffer,
        { 'X-Chunk-Sha256': digest });
      buffer = null; result = await response.json();
    } catch (error) {
      buffer = null;
      if (tries >= 3) { fail(x, 'Connection', 'connection lost; Retry unfinished when receiving is open'); return; }
      await wait([1000, 4000, 16000][tries++]); continue;
    }
    if (response.ok || response.status === 409) {
      if (!validOffset(result.offset, x.size) || result.offset <= x.offset ||
          (response.ok && result.offset > end) || (!response.ok && ++conflicts > 3)) {
        fail(x, 'Position', 'saved position did not advance; Retry unfinished'); return;
      }
      x.offset = result.offset; credit(x, x.offset); tries = 0;
      if (response.ok) conflicts = 0;
      summary(); continue;
    }
    if (result.error === 'no_room') {
      fail(x, 'No room', 'check storage access and free space on the handheld, then Retry unfinished'); return;
    }
    fail(x, result.error === 'unwritable' ? "Couldn't save" : 'Transfer stopped',
      result.error === 'unwritable' ? 'could not save; check storage, then Retry unfinished' :
        'file was not accepted; check the source and receiving session, then Retry unfinished');
    return;
  }
  await publish(x);
}
async function publish(x) {
  try {
    var response = await json('POST', '/publish', { id: x.id }), result = await response.json();
    if (response.ok && result.published && result.completionError) {
      fail(x, 'File saved; related files pending', 'Retry unfinished to check completion; ' + result.completionError);
    }
    else if (response.ok && result.published) finish(x, false);
    else if (response.ok && result.error === 'members_pending') {
      x.missing = Array.isArray(result.missing) ? result.missing : [];
      x.status = 'waiting'; waiting.push(x);
      taskLine(x, x.missing.length ? 'waiting for ' + x.missing.join(', ') : 'waiting for referenced files...', '');
    }
    else if (result.error === 'name_conflict' || result.error === 'folder_unavailable') refused(x, 'NameConflict');
    else if (result.error === 'check_unavailable') {
      fail(x, 'Not checked yet', 'the handheld could not check where the file is just now; Retry unfinished to check');
    }
    else if (result.error === 'publish_unconfirmed') {
      fail(x, 'Completion unknown',
        'the file is saved, but its place could not be confirmed; Retry unfinished to check');
    }
    else fail(x, "Couldn't save", 'could not finish saving; Retry unfinished to check the saved state');
  } catch (error) {
    fail(x, 'Completion unknown', 'completion could not be confirmed; Retry unfinished to check the saved state');
  }
}
function sha256(buf) {
  if (window.crypto && crypto.subtle) {
    return crypto.subtle.digest('SHA-256', buf).then(function (d) { return hex(new Uint8Array(d)); });
  }
  return Promise.resolve(hex(fallback(new Uint8Array(buf))));
}
function hex(bytes) { var s = ''; for (var i = 0; i < bytes.length; i++) s += (bytes[i] < 16 ? '0' : '') + bytes[i].toString(16); return s; }
var K = [0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,
    0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,
    0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
    0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,
    0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,
    0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
function SHA256State() {
  this.h = new Uint32Array([0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19]);
  this.w = new Uint32Array(64); this.buffer = new Uint8Array(64); this.used = 0; this.length = 0;
}
SHA256State.prototype.block = function (bytes, offset) {
  var H = this.h, w = this.w, dv = new DataView(bytes.buffer, bytes.byteOffset + offset, 64);
    for (var t = 0; t < 16; t++) w[t] = dv.getUint32(t * 4);
    for (t = 16; t < 64; t++) {
      var a0 = w[t - 15], a1 = w[t - 2];
      var s0 = ((a0 >>> 7) | (a0 << 25)) ^ ((a0 >>> 18) | (a0 << 14)) ^ (a0 >>> 3);
      var s1 = ((a1 >>> 17) | (a1 << 15)) ^ ((a1 >>> 19) | (a1 << 13)) ^ (a1 >>> 10);
      w[t] = (w[t - 16] + s0 + w[t - 7] + s1) >>> 0;
    }
    var a = H[0], b = H[1], c = H[2], d = H[3], e = H[4], f = H[5], g = H[6], h = H[7];
    for (t = 0; t < 64; t++) {
      var S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
      var ch = (e & f) ^ (~e & g), t1 = (h + S1 + ch + K[t] + w[t]) >>> 0;
      var S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
      var mj = (a & b) ^ (a & c) ^ (b & c), t2 = (S0 + mj) >>> 0;
      h = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0;
    }
    H[0] = (H[0] + a) >>> 0; H[1] = (H[1] + b) >>> 0; H[2] = (H[2] + c) >>> 0; H[3] = (H[3] + d) >>> 0;
    H[4] = (H[4] + e) >>> 0; H[5] = (H[5] + f) >>> 0; H[6] = (H[6] + g) >>> 0; H[7] = (H[7] + h) >>> 0;
};
SHA256State.prototype.update = function (bytes) {
  this.length += bytes.length;
  var offset = 0;
  if (this.used) {
    var count = Math.min(64 - this.used, bytes.length);
    this.buffer.set(bytes.subarray(0, count), this.used); this.used += count; offset = count;
    if (this.used < 64) return;
    this.block(this.buffer, 0); this.used = 0;
  }
  while (offset + 64 <= bytes.length) { this.block(bytes, offset); offset += 64; }
  this.buffer.set(bytes.subarray(offset), 0); this.used = bytes.length - offset;
};
SHA256State.prototype.finish = function () {
  var n = this.used < 56 ? 64 : 128, padding = new Uint8Array(n), bits = this.length * 8;
  padding.set(this.buffer.subarray(0, this.used)); padding[this.used] = 0x80;
  var lengths = new DataView(padding.buffer);
  lengths.setUint32(n - 4, bits >>> 0); lengths.setUint32(n - 8, Math.floor(bits / 4294967296));
  for (var offset = 0; offset < n; offset += 64) this.block(padding, offset);
  var out = new Uint8Array(32), view = new DataView(out.buffer);
  for (var i = 0; i < 8; i++) view.setUint32(i * 4, this.h[i]);
  return out;
};
function fallback(m) { var digest = new SHA256State(); digest.update(m); return digest.finish(); }
// Library management (IMP-32.11, baseline 1089): text is only ever set as text, never as markup.
var games = [];
function libraryStatus(text, cls) { el('libraryStatus').textContent = text; el('libraryStatus').className = cls || ''; }
function change(game, value, done) {
  value.id = game.id;
  json('POST', '/game', value).then(function (r) {
    if (r.status === 409) { libraryStatus('That game changed on the handheld. Show my games again.', 'bad'); return; }
    if (r.status === 422) { libraryStatus('That title cannot be kept. Use letters, numbers and ordinary punctuation.', 'bad'); return; }
    if (!r.ok) { libraryStatus('Not kept. Try again.', 'bad'); return; }
    done(); libraryStatus('Kept: ' + game.title, 'ok');
  }, function () { libraryStatus('The handheld could not be reached. Check that receiving is still open.', 'bad'); });
}
function gameRow(game) {
  var li = document.createElement('li'); li.className = 'game';
  var name = document.createElement('input'); name.type = 'text'; name.maxLength = 120; name.value = game.title;
  name.setAttribute('aria-label', 'Title');
  var system = document.createElement('span'); system.className = 'system'; system.textContent = game.system;
  var keep = document.createElement('button'); keep.textContent = 'Keep title';
  keep.onclick = function () { var t = name.value.trim(); if (!t) return;
    change(game, { title: t }, function () { game.title = t; game.ownTitle = true; reset.hidden = false; }); };
  var reset = document.createElement('button'); reset.textContent = 'Use the found title'; reset.hidden = !game.ownTitle;
  reset.onclick = function () { change(game, { title: null }, function () { reset.hidden = true; load(); }); };
  var fav = document.createElement('button'); fav.textContent = game.favorite ? 'Favorite: yes' : 'Favorite: no';
  fav.onclick = function () { var next = !game.favorite;
    change(game, { favorite: next }, function () { game.favorite = next; fav.textContent = next ? 'Favorite: yes' : 'Favorite: no'; }); };
  var hide = document.createElement('button'); hide.textContent = 'Hide';
  hide.onclick = function () { change(game, { hidden: true }, function () { li.remove(); }); };
  li.appendChild(name); li.appendChild(keep); li.appendChild(reset); li.appendChild(fav); li.appendChild(hide);
  li.appendChild(system); return li;
}
function render() {
  var words = el('filter').value.trim().toLowerCase(), list = el('games'), shown = 0;
  while (list.firstChild) list.removeChild(list.firstChild);
  games.forEach(function (game) {
    if (words && game.title.toLowerCase().indexOf(words) < 0) return;
    if (shown++ < 300) list.appendChild(gameRow(game));
  });
  if (shown > 300) libraryStatus('Showing 300 of ' + shown + '. Type part of a name to find the others.', '');
}
function load() {
  libraryStatus('Reading your library…', '');
  call('GET', '/library').then(function (r) {
    if (!r.ok) { libraryStatus('The library could not be read. Try again.', 'bad'); return; }
    return r.json().then(function (o) {
      games = o.games || []; el('filter').hidden = false;
      libraryStatus(games.length + (o.more ? '+' : '') + ' games.', ''); render();
    });
  }, function () { libraryStatus('The handheld could not be reached. Check that receiving is still open.', 'bad'); });
}
el('loadLibrary').onclick = load;
el('filter').oninput = render;
})();"""
}
