/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
'use strict';

// Data only. This codec has no network, device-command, DOM or storage authority.
const ThemeWorkspaceFile = (() => {
  const FORMAT = 'goldenage-retro-pc-work';
  const limits = Object.freeze({picture:32*1024*1024,metadata:16384,envelope:1024,file:44756652,depth:8});
  const areas = ['looks','elements','colors','text','pictures','layout','sizes','brand','icons'];
  const forbidden = new Set(['__proto__','prototype','constructor']);
  const messages = Object.freeze({
    invalid:'This recovery copy is unsupported or damaged. Your current work is unchanged.',
    large:'This recovery copy is too large. Your current work is unchanged.',
    device:'This recovery copy belongs to another handheld. Your current work is unchanged.',
    support:'This recovery copy needs controls unavailable on this device build. Your current work is unchanged.',
    browser:'This browser could not check the recovery copy. Your current work is unchanged.'
  });
  class RecoveryError extends Error {
    constructor(code) { super(messages[code]); this.code = code; }
  }
  const fail = code => { throw new RecoveryError(code); };
  function record(value, keys) {
    if (!value || typeof value !== 'object' || Array.isArray(value) ||
        ![null,Object.prototype].includes(Object.getPrototypeOf(value))) fail('invalid');
    const own = Object.keys(value);
    if (own.length !== keys.length || own.some(key => forbidden.has(key) || !keys.includes(key))) fail('invalid');
    return value;
  }
  function short(value, maximum, nonempty = false) {
    if (typeof value !== 'string' || value.length > maximum || nonempty && !value.trim()) fail('invalid');
    return value;
  }
  function identity(value) {
    if (typeof value !== 'string' || value.length > 128 ||
        !(/^[0-9a-f]{64}$/i.test(value) || /^(?:[0-9a-f]{2}: *){31}[0-9a-f]{2}$/i.test(value))) fail('invalid');
    return value.replace(/[: ]/g,'').toLowerCase();
  }
  function supported(set, key) {
    if (!(set instanceof Set) || !set.has(key)) fail('support');
  }
  function workspace(value, support) {
    record(value,['version','selection','drafts','lookDraft','nameDraft']);
    if (value.version !== 2) fail('invalid');
    const s = record(value.selection,['area','element','key','picture','advanced','screen']);
    if (!areas.includes(s.area) || typeof s.advanced !== 'boolean' ||
        !['both','main','companion'].includes(s.screen) ||
        !s.advanced && ['sizes','brand','icons'].includes(s.area)) fail('invalid');
    if ((s.area === 'looks' || value.lookDraft !== null) && support?.looks !== true) fail('support');
    for (const key of ['element','picture']) short(s[key],64,true);
    short(s.key,64); // Looks, or an area with no offered fields, has no scalar selection.
    supported(support?.elements,s.element);
    if (s.key !== '') supported(support?.fields,s.key);
    supported(support?.pictures,s.picture);
    const raw = value.drafts;
    if (!raw || typeof raw !== 'object' || Array.isArray(raw) ||
        ![null,Object.prototype].includes(Object.getPrototypeOf(raw))) fail('invalid');
    const keys = Object.keys(raw), drafts = Object.create(null);
    if (keys.length > 32) fail('large');
    for (const key of keys) {
      short(key,64,true); if (forbidden.has(key)) fail('invalid'); supported(support?.fields,key);
      const draft = record(raw[key],['value','action']);
      short(draft.value,key === 'icon.pack' ? 256 : 128);
      if (!['set','match'].includes(draft.action)) fail('invalid');
      drafts[key] = {value:draft.value,action:draft.action};
    }
    let lookDraft = null;
    if (value.lookDraft !== null) {
      const reminder = record(value.lookDraft,['kind','label']);
      if (!['default','saved','bundled'].includes(reminder.kind)) fail('invalid');
      short(reminder.label,128,true); lookDraft = {kind:reminder.kind,label:reminder.label};
    }
    short(value.nameDraft,48);
    const result = {version:2,selection:{area:s.area,element:s.element,key:s.key,picture:s.picture,
      advanced:s.advanced,screen:s.screen},drafts,lookDraft,nameDraft:value.nameDraft};
    if (new TextEncoder().encode(JSON.stringify(result)).length > limits.metadata) fail('large');
    return result;
  }
  function pictureTarget(key, support) {
    short(key,64,true);
    if (!/^(backdrop\.(BOTH|MAIN|COMPANION)|overlay\.[a-z0-9_-]+)$/.test(key)) fail('invalid');
    supported(support?.pictures,key);
  }
  function fileBudget(size, metadata, dataLength) {
    if (size > limits.file) fail('large');
    if (size-dataLength-new TextEncoder().encode(JSON.stringify(metadata)).length > limits.envelope) fail('large');
  }
  async function digest(bytes) {
    try {
      const hash = new Uint8Array(await crypto.subtle.digest('SHA-256',bytes));
      return Array.from(hash,byte => byte.toString(16).padStart(2,'0')).join('');
    } catch (_) { fail('browser'); }
  }
  function base64(bytes) {
    const chunks = [];
    for (let start = 0; start < bytes.length; start += 16384) {
      // Fixed 16 KiB calls avoid a picture-sized argument list or per-byte string ropes.
      chunks.push(String.fromCharCode(...bytes.subarray(start,start+16384)));
    }
    return btoa(chunks.join(''));
  }
  function unbase64(text, size) {
    if (typeof text !== 'string' || text.length !== 4*Math.ceil(size/3)) fail('invalid');
    const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
    const padding = (3-size%3)%3, end = text.length-padding;
    for (let index = 0; index < end; index++) if (alphabet.indexOf(text[index]) < 0) fail('invalid');
    for (let index = end; index < text.length; index++) if (text[index] !== '=') fail('invalid');
    const tail = alphabet.indexOf(text[end-1]);
    if (padding === 2 && (tail & 15) !== 0 || padding === 1 && (tail & 3) !== 0) fail('invalid');
    const binary = atob(text);
    if (binary.length !== size) fail('invalid');
    const bytes = new Uint8Array(size);
    for (let index = 0; index < size; index++) bytes[index] = binary.charCodeAt(index);
    return bytes;
  }
  function preflight(text) {
    let depth = 0, quoted = false, escaped = false;
    for (let index = 0; index < text.length; index++) {
      const char = text[index];
      if (quoted) {
        if (escaped) escaped = false;
        else if (char === '\\') escaped = true;
        else if (char === '"') quoted = false;
      } else if (char === '"') quoted = true;
      else if (char === '{' || char === '[') { if (++depth > limits.depth) fail('invalid'); }
      else if (char === '}' || char === ']') { if (--depth < 0) fail('invalid'); }
    }
    if (quoted || depth !== 0) fail('invalid');
  }
  async function encode(device, metadata, picture, support) {
    try {
      const fingerprint = identity(device), saved = workspace(metadata,support);
      let image = null;
      if (picture !== null) {
        record(picture,['key','blob']);
        const key = picture.key; pictureTarget(key,support);
        const blob = picture.blob;
        if (!(blob instanceof Blob) || blob.size < 1 || blob.size > limits.picture) fail('large');
        const bytes = new Uint8Array(await blob.arrayBuffer());
        if (bytes.length !== blob.size) fail('invalid');
        image = {key:key,size:bytes.length,sha256:await digest(bytes),data:base64(bytes)};
      }
      const file = new Blob([JSON.stringify({format:FORMAT,version:1,device:fingerprint,workspace:saved,picture:image})],
        {type:'application/json'});
      fileBudget(file.size,saved,image?.data.length || 0);
      return file;
    } catch (error) { if (error instanceof RecoveryError) throw error; fail('invalid'); }
  }
  async function decode(file, device, support) {
    try {
      if (!(file instanceof Blob) || file.size < 1) fail('invalid');
      if (file.size > limits.file) fail('large');
      const fingerprint = identity(device), buffer = await file.arrayBuffer();
      if (buffer.byteLength !== file.size || buffer.byteLength > limits.file) fail('invalid');
      const text = new TextDecoder('utf-8',{fatal:true}).decode(buffer).trim();
      preflight(text);
      const value = JSON.parse(text);
      if (JSON.stringify(value) !== text) fail('invalid');
      record(value,['format','version','device','workspace','picture']);
      if (value.format !== FORMAT || value.version !== 1 || typeof value.device !== 'string' ||
          !/^[0-9a-f]{64}$/.test(value.device)) fail('invalid');
      if (value.device !== fingerprint) fail('device');
      const saved = workspace(value.workspace,support);
      let picture = null;
      if (value.picture !== null) {
        const image = record(value.picture,['key','size','sha256','data']); pictureTarget(image.key,support);
        if (!Number.isSafeInteger(image.size) || image.size < 1 || image.size > limits.picture) fail('large');
        if (typeof image.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(image.sha256)) fail('invalid');
        const bytes = unbase64(image.data,image.size);
        if (await digest(bytes) !== image.sha256) fail('invalid');
        picture = {key:image.key,blob:new Blob([bytes]),size:image.size,sha256:image.sha256};
      }
      fileBudget(file.size,saved,value.picture?.data.length || 0);
      return {device:fingerprint,workspace:saved,picture};
    } catch (error) { if (error instanceof RecoveryError) throw error; fail('invalid'); }
  }
  return Object.freeze({identity,encode,decode,limits});
})();
