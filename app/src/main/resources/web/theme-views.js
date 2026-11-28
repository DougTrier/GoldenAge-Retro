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
const names = {main:'Main screen',companion:'Second screen'};
const elementKeys = new Set(['button','primaryButton','playButton','favoriteButton','gameCard','platformRow','tab','panel','dialog','searchField','focusRing','overlay']);
const maximumBytes = 4*1024*1024, freshnessMs = 2500;
const byId = id => document.getElementById(id);
const viewLabel = view => view.label === names[view.screen] ? view.label : names[view.screen]+' · '+view.label;

/** Ephemeral readouts only. Theme drafts and acknowledgements remain owned by the workspace. */
class GoldenAgeThemeViews {
  constructor(request, currentRevision, canNavigate = () => true, trialState = null, selectionLocked = () => false) {
    this.request = request; this.currentRevision = currentRevision; this.trialState = trialState;
    this.canNavigate = canNavigate; this.selectionLocked = selectionLocked;
    this.navigation = null; this.companion = null; this.element = null; this.elementTarget = null;
    this.details = null; this.detailsRendered = null;
    this.navigationBusy = false; this.navigationAbort = null;
    this.epoch = 0; this.selected = 'both'; this.running = false; this.disabled = false;
    this.timer = null; this.abort = null; this.round = 0; this.slots = Object.create(null);
    document.addEventListener('visibilitychange',() => document.hidden ? this.stop() : this.start());
    window.addEventListener('pagehide',() => this.stop());
    window.addEventListener('pageshow',() => this.start());
    document.querySelectorAll('[data-theme-context]').forEach(button => button.addEventListener('click',() => this.navigate(button.dataset.themeContext)));
    const scene = byId('companionScene');
    scene?.addEventListener('change',() => this.selectCompanion(scene.value));
    const details = byId('detailsGame');
    details?.addEventListener('change',() => this.selectDetails(details.value));
  }
  ready() { return typeof createImageBitmap === 'function' && !document.hidden && !byId('editor').hidden && !this.disabled && !this.navigationBusy; }
  select(screen) {
    if (this.selected === screen) return;
    this.selected = screen; this.reset(); this.start();
  }
  changed() {
    const revision = this.currentRevision();
    if (this.lastRevision !== revision || this.disabled) { this.lastRevision = revision; this.disabled = false; this.reset(); }
    this.start();
  }
  reset() {
    this.epoch++; clearTimeout(this.timer); this.timer = null; this.abort?.abort(); this.abort = null;
    this.running = false;
    for (const screen of Object.keys(names)) this.clear(screen,'Theme view unavailable.');
  }
  stop(disable = false) {
    if (disable) this.disabled = true;
    this.navigationAbort?.abort(); this.navigation = null; this.companion = null; this.element = null; this.details = null; this.renderNavigation();
    this.reset(); byId('viewStatus').textContent = 'Theme views unavailable';
  }
  navigationState(value) {
    if (!value || typeof value.source !== 'string' || !/^[0-9a-f]{32}$/.test(value.source) || !Number.isSafeInteger(value.turn) || value.turn < 0 || !['library','controls','details'].includes(value.context)) throw new Error('Invalid theme context');
    return {source:value.source,turn:value.turn,context:value.context};
  }
  companionState(value) {
    const navigation = this.navigationState(value);
    if (!['default','resting','wall'].includes(value.companion) || typeof value.companionAvailable !== 'boolean') throw new Error('Invalid companion scene');
    return {...navigation,companion:value.companion,companionAvailable:value.companionAvailable};
  }
  elementState(value) {
    const companion = this.companionState(value);
    if (!elementKeys.has(value.element)) throw new Error('Invalid element preview');
    return {...companion,element:value.element};
  }
  setElementTarget(element) { this.elementTarget = elementKeys.has(element) ? element : null; }
  renderNavigation() {
    const element = byId('element');
    if (element) element.disabled = this.navigationBusy || !!this.selectionLocked();
    const controls = byId('contextControls');
    if (controls) {
      controls.hidden = !this.navigation;
      controls.querySelectorAll('[data-theme-context]').forEach(button => {
        button.disabled = this.navigationBusy || !this.canNavigate();
        button.setAttribute('aria-pressed',String(button.dataset.themeContext === this.navigation?.context));
      });
    }
    const scenes = byId('companionSceneControls'), scene = byId('companionScene');
    if (scenes && scene) {
      scenes.hidden = !this.navigation || !this.companion?.companionAvailable;
      scene.disabled = this.navigationBusy || !this.canNavigate();
      if (!this.navigationBusy) scene.value = this.companion?.companion || 'default';
    }
    this.renderDetails();
  }
  detailsState(value) {
    const token = value => typeof value === 'string' && /^[0-9a-f]{32}$/.test(value);
    if (!value || Object.keys(value).sort().join(',') !== 'choices,selected,source,turn' || !token(value.source) ||
        !Number.isSafeInteger(value.turn) || value.turn < 0 || !Array.isArray(value.choices) || value.choices.length > 40) throw new Error('Invalid Details choices');
    const seen = new Set();
    for (const item of value.choices) {
      if (!item || Object.keys(item).sort().join(',') !== 'choice,label' || !token(item.choice) || seen.has(item.choice) ||
          typeof item.label !== 'string' || item.label.length > 256 || !item.label.trim()) throw new Error('Invalid Details choice');
      seen.add(item.choice);
    }
    if (value.selected !== null && (!token(value.selected) || !seen.has(value.selected))) throw new Error('Invalid selected Details choice');
    return {source:value.source,turn:value.turn,choices:value.choices.map(item => ({choice:item.choice,label:item.label})),selected:value.selected};
  }
  detailsMatches() {
    return !!this.navigation && !!this.details && this.navigation.source === this.details.source && this.navigation.turn === this.details.turn;
  }
  renderDetails() {
    const group = byId('detailsControls'), select = byId('detailsGame'), hint = byId('detailsHint');
    if (!group || !select || !hint) return;
    const matched = this.detailsMatches();
    group.hidden = !matched || this.navigation.context === 'controls' && !this.details.choices.length;
    select.disabled = !matched || this.navigationBusy || !this.canNavigate() || !this.details.choices.length;
    if (!matched) {
      if (this.detailsRendered !== null) select.replaceChildren();
      this.detailsRendered = null; select.value = ''; select.title = ''; hint.hidden = true; return;
    }
    const state = this.details, key = JSON.stringify(state);
    if (key !== this.detailsRendered) {
      const empty = document.createElement('option'); empty.value = '';
      empty.textContent = state.choices.length ? 'Choose a local game' : 'No local game available';
      const options = state.choices.map(item => {
        const option = document.createElement('option'); option.value = item.choice; option.textContent = item.label; return option;
      });
      select.replaceChildren(empty,...options); this.detailsRendered = key;
    }
    select.value = state.selected || '';
    select.title = state.choices.find(item => item.choice === state.selected)?.label || '';
    hint.hidden = !!state.choices.length;
    hint.textContent = 'Choose a local game in Library view.';
  }
  async readDetails(controller, epoch) {
    const navigation = this.navigation;
    if (!navigation) { if (epoch === this.epoch) { this.details = null; this.renderDetails(); } return; }
    try {
      const response = await this.request('GET','/theme/details',undefined,{signal:controller.signal});
      let value = null;
      if (response.status !== 404) {
        if (!response.ok) throw new Error('Details unavailable');
        value = this.detailsState(await response.json());
        if (value.source !== navigation.source || value.turn !== navigation.turn) throw new Error('Details changed');
      }
      if (epoch === this.epoch && this.navigation === navigation && !document.hidden && !this.disabled) {
        this.details = value; this.renderDetails();
      }
    } catch (_) { if (epoch === this.epoch) { this.details = null; this.renderDetails(); } }
  }
  async selectDetails(choice) {
    if (!this.ready() || !this.canNavigate() || !this.detailsMatches() ||
        !this.details.choices.some(item => item.choice === choice)) return;
    if (this.navigation.context === 'details' && this.details.selected === choice) return;
    const command = {source:this.navigation.source,turn:this.navigation.turn,choice:choice};
    this.reset(); this.navigationBusy = true; this.renderNavigation();
    const epoch = this.epoch;
    const message = byId('contextStatus'); message.hidden = false; message.textContent = 'Opening the native Details preview…';
    const controller = new AbortController(); this.navigationAbort = controller;
    const deadline = setTimeout(() => controller.abort(),2500);
    try {
      const response = await this.request('POST','/theme/details',command,{signal:controller.signal});
      if (!response.ok) throw new Error('Details changed');
      const value = this.detailsState(await response.json());
      if (value.source !== command.source || value.turn < command.turn || value.selected !== choice) throw new Error('Details changed');
      if (epoch === this.epoch && !document.hidden && !this.disabled) {
        this.navigation = {source:value.source,turn:value.turn,context:'details'};
        this.companion = null; this.element = null; this.details = value;
        message.textContent = 'Reading the selected native Details preview…';
      }
    } catch (_) {
      if (epoch === this.epoch) {
        this.navigation = null; this.companion = null; this.element = null; this.details = null;
        message.textContent = 'Could not confirm this game preview. Read the current Library choices before choosing again.';
      }
    } finally {
      clearTimeout(deadline); this.navigationAbort = null; this.navigationBusy = false; this.renderNavigation(); this.start();
    }
  }
  async readNavigation(controller, epoch) {
    try {
      let response = await this.request('GET','/theme/element',undefined,{signal:controller.signal});
      let element = null, companion = null, value = null;
      if (response.status === 404) response = await this.request('GET','/theme/companion',undefined,{signal:controller.signal});
      else if (response.ok) element = this.elementState(await response.json());
      if (element) {
        companion = this.companionState(element); value = this.navigationState(element);
      } else if (response.status === 404) {
        response = await this.request('GET','/theme/navigation',undefined,{signal:controller.signal});
        if (response.ok) value = this.navigationState(await response.json());
      } else if (response.ok) {
        companion = this.companionState(await response.json()); value = this.navigationState(companion);
      }
      if (epoch === this.epoch) { this.navigation = value; this.companion = companion; this.element = element; this.renderNavigation(); }
    } catch (_) { if (epoch === this.epoch) { this.navigation = null; this.companion = null; this.element = null; this.renderNavigation(); } }
  }

  async navigate(context) {
    if (!this.ready() || !this.canNavigate() || !this.navigation || !['library','controls'].includes(context)) return;
    if (context === 'controls' && this.element && this.elementTarget) return this.selectElement(this.elementTarget);
    const command = {source:this.navigation.source,turn:this.navigation.turn,context:context};
    this.reset(); this.navigationBusy = true; this.renderNavigation();
    const epoch = this.epoch;
    const message = byId('contextStatus'); message.hidden = false; message.textContent = 'Switching the handheld’s theme view…';
    const controller = new AbortController(); this.navigationAbort = controller;
    const deadline = setTimeout(() => controller.abort(),2500);
    try {
      const response = await this.request('POST','/theme/navigation',command,{signal:controller.signal});
      if (!response.ok) throw new Error('Context changed');
      const value = this.navigationState(await response.json());
      if (value.source !== command.source || value.turn < command.turn || value.context !== context) throw new Error('Context changed');
      if (epoch === this.epoch && !document.hidden && !this.disabled) { this.navigation = value; message.textContent = 'Reading the selected native view…'; }
    } catch (_) { if (epoch === this.epoch) message.textContent = 'Could not confirm the selected view. Refresh the connection before choosing again.'; }
    finally {
      clearTimeout(deadline); this.navigationAbort = null; this.navigationBusy = false; this.renderNavigation(); this.start();
    }
  }
  async selectCompanion(scene) {
    if (!this.ready() || !this.canNavigate() || !this.navigation || !this.companion?.companionAvailable || !['default','resting','wall'].includes(scene)) return;
    const command = {source:this.navigation.source,turn:this.navigation.turn,companion:scene};
    this.reset(); this.navigationBusy = true; this.renderNavigation();
    const epoch = this.epoch;
    const message = byId('contextStatus'); message.hidden = false; message.textContent = 'Switching the second-screen preview…';
    const controller = new AbortController(); this.navigationAbort = controller;
    const deadline = setTimeout(() => controller.abort(),2500);
    try {
      const response = await this.request('POST','/theme/companion',command,{signal:controller.signal});
      if (!response.ok) throw new Error('Scene changed');
      const value = this.companionState(await response.json());
      if (value.source !== command.source || value.turn < command.turn || value.companion !== scene || !value.companionAvailable) throw new Error('Scene changed');
      if (epoch === this.epoch && !document.hidden && !this.disabled) {
        this.navigation = this.navigationState(value); this.companion = value;
        message.textContent = 'Reading the selected native view…';
      }
    } catch (_) {
      if (epoch === this.epoch) {
        this.navigation = null; this.companion = null;
        message.textContent = 'Could not confirm the selected scene. Read the current device view before choosing again.';
      }
    } finally {
      clearTimeout(deadline); this.navigationAbort = null; this.navigationBusy = false; this.renderNavigation(); this.start();
    }
  }
  async selectElement(element, onlyIfControls = false) {
    if (!this.ready() || !this.canNavigate() || !this.navigation || !this.element || !elementKeys.has(element)) return;
    if (onlyIfControls && this.navigation.context !== 'controls') return;
    if (this.navigation.context === 'controls' && this.element.element === element) return;
    const command = {source:this.navigation.source,turn:this.navigation.turn,element:element};
    this.reset(); this.navigationBusy = true; this.renderNavigation();
    const epoch = this.epoch;
    const message = byId('contextStatus'); message.hidden = false; message.textContent = 'Showing the selected native element preview…';
    const controller = new AbortController(); this.navigationAbort = controller;
    const deadline = setTimeout(() => controller.abort(),2500);
    try {
      const response = await this.request('POST','/theme/element',command,{signal:controller.signal});
      if (!response.ok) throw new Error('Preview changed');
      const value = this.elementState(await response.json());
      if (value.source !== command.source || value.turn < command.turn || value.context !== 'controls' || value.element !== element) throw new Error('Preview changed');
      if (epoch === this.epoch && !document.hidden && !this.disabled) {
        this.navigation = this.navigationState(value); this.companion = this.companionState(value); this.element = value;
        message.textContent = 'Reading the selected native element preview…';
      }
    } catch (_) {
      if (epoch === this.epoch) {
        this.navigation = null; this.companion = null; this.element = null;
        message.textContent = 'Could not confirm the element preview. Read the current device view before choosing again.';
      }
    } finally {
      clearTimeout(deadline); this.navigationAbort = null; this.navigationBusy = false; this.renderNavigation(); this.start();
    }
  }
  clear(screen, message) {
    const canvas = byId(screen+'Frame'); canvas.hidden = true; canvas.width = 0; canvas.height = 0;
    const section = byId(screen+'View'); section.querySelector('.screen-empty').hidden = false;
    section.querySelector('.screen-label').textContent = names[screen];
    byId(screen+'FrameStatus').textContent = message;
    delete this.slots[screen];
  }
  sources(value) {
    if (!value || !Number.isSafeInteger(value.revision) || value.revision < 0 || !Array.isArray(value.views) || value.views.length > 2) throw new Error('Invalid theme views');
    const screens = new Set(), displays = new Set(), ids = new Set();
    for (const view of value.views) {
      if (!Object.hasOwn(names,view.screen) || !/^[0-9a-f]{32}$/.test(view.source) || !/^[a-z]{1,24}$/.test(view.kind) || typeof view.label !== 'string' || view.label.length < 1 || view.label.length > 100 || !Number.isSafeInteger(view.epoch) || view.epoch < 0 || !Number.isSafeInteger(view.display) || view.display < 0 || !Number.isSafeInteger(view.width) || !Number.isSafeInteger(view.height) || view.width < 1 || view.height < 1 || view.width > 960 || view.height > 960 || screens.has(view.screen) || displays.has(view.display) || ids.has(view.source)) throw new Error('Invalid theme source');
      screens.add(view.screen); displays.add(view.display); ids.add(view.source);
    }
    if (value.trial != null && (typeof value.trial !== 'string' || !/^[0-9a-f]{32}$/.test(value.trial))) throw new Error('Invalid view trial');
    if (value.revision < (this.currentRevision() ?? 0)) throw new Error('Older theme view');
    return value;
  }
  async start() {
    if (this.running || !this.ready()) return;
    this.running = true; const epoch = this.epoch;
    const controller = new AbortController(); this.abort = controller;
    const deadline = setTimeout(() => controller.abort(),freshnessMs);
    try {
      await this.readNavigation(controller,epoch);
      if (epoch !== this.epoch || !this.ready()) return;
      await this.readDetails(controller,epoch);
      if (epoch !== this.epoch || !this.ready()) return;
      const response = await this.request('GET','/theme/views',undefined,{signal:controller.signal});
      if ([401,403,404].includes(response.status)) { this.disabled = true; throw new Error('View connection unavailable'); }
      if (!response.ok) throw new Error('View connection unavailable');
      const meta = this.sources(await response.json());
      if (epoch !== this.epoch || !this.ready()) return;
      if (this.trialState && Object.hasOwn(meta,'trial') && meta.trial !== this.trialState.current()) {
        if (this.trialState.changed()) { this.reset(); return; }
        throw new Error('Trial state changed');
      }
      this.updateSources(meta);
      const visible = meta.views.filter(view => this.selected === 'both' || this.selected === view.screen);
      if (visible.length) await this.frame(visible[this.round++ % visible.length],meta.revision,epoch,controller);
      if (epoch !== this.epoch || !this.ready()) return;
      for (const screen of Object.keys(names)) { const slot = this.slots[screen]; if (slot?.at && performance.now()-slot.at > freshnessMs) this.clear(screen,'Theme view expired.'); }
      byId('viewStatus').textContent = visible.some(view => this.slots[view.screen]?.at) ? 'Live theme views · still refresh' : 'Theme views unavailable';
    } catch (_) {
      if (epoch === this.epoch) {
        for (const screen of Object.keys(names)) this.clear(screen,'Theme view unavailable. Keep computer editing open on the handheld.');
        byId('viewStatus').textContent = 'Theme views unavailable';
      }
    } finally {
      clearTimeout(deadline);
      if (epoch === this.epoch) {
        this.running = false; this.abort = null;
        if (this.ready()) this.timer = setTimeout(() => this.start(),600);
      }
    }
  }
  updateSources(meta) {
    for (const screen of Object.keys(names)) {
      const source = meta.views.find(view => view.screen === screen);
      const slot = this.slots[screen];
      if (!source || this.selected !== 'both' && screen !== this.selected) this.clear(screen,'No displayed theme view available.');
      else {
        if (!slot || slot.source !== source.source || slot.epoch !== source.epoch || slot.revision !== meta.revision || slot.width !== source.width || slot.height !== source.height || slot.at && performance.now()-slot.at > freshnessMs) {
          this.clear(screen,'Reading the displayed theme view…');
          this.slots[screen] = {...source,revision:meta.revision,at:0};
        }
        byId(screen+'View').querySelector('.screen-label').textContent = viewLabel(source);
      }
    }
  }
  async frame(view, revision, epoch, controller) {
    const began = performance.now(); let bitmap = null;
    try {
      const path = '/theme/view/frame?screen='+view.screen+'&source='+view.source+'&revision='+revision+'&epoch='+view.epoch;
      const response = await this.request('GET',path,undefined,{signal:controller.signal});
      if (response.status === 429) return;
      const bytes = Number(response.headers.get('Content-Length'));
      if (!response.ok || response.headers.get('Content-Type') !== 'image/png' || !Number.isSafeInteger(bytes) || bytes < 8 || bytes > maximumBytes || response.headers.get('X-Goldenage-View-Source') !== view.source || response.headers.get('X-Goldenage-View-Screen') !== view.screen || response.headers.get('X-Goldenage-View-Revision') !== String(revision) || response.headers.get('X-Goldenage-View-Epoch') !== String(view.epoch)) throw new Error('View changed');
      const blob = await response.blob(); if (blob.size !== bytes) throw new Error('Incomplete view');
      bitmap = await createImageBitmap(blob);
      if (epoch !== this.epoch || !this.ready() || this.slots[view.screen]?.source !== view.source || this.slots[view.screen]?.epoch !== view.epoch || revision < (this.currentRevision() ?? 0) || performance.now()-began > freshnessMs) return;
      if (bitmap.width !== view.width || bitmap.height !== view.height) throw new Error('View resized');
      const canvas = byId(view.screen+'Frame'); canvas.width = bitmap.width; canvas.height = bitmap.height;
      canvas.getContext('2d').drawImage(bitmap,0,0); canvas.hidden = false;
      byId(view.screen+'View').querySelector('.screen-empty').hidden = true;
      canvas.setAttribute('aria-label',viewLabel(view));
      this.slots[view.screen].at = began;
      byId(view.screen+'FrameStatus').textContent = 'Live '+view.label.toLowerCase()+' · updated just now';
      const message = byId('contextStatus'); if (message && this.navigation && view.kind === this.navigation.context) message.hidden = true;
    } finally { if (bitmap) bitmap.close(); }
  }
}
window.GoldenAgeThemeViews = GoldenAgeThemeViews;
})();
