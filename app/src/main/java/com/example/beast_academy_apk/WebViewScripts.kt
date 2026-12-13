package com.example.beast_academy_apk

/** Browser-side adapters, installed once for each document. */
internal object WebViewScripts {
    val pauseAudio = """
    (function() {
      function pauseWindow(target) {
        try {
          target.document.querySelectorAll('audio, video').forEach(function(el) {
            el.pause();
          });
        } catch(e) {}
        try {
          if (target.Howler) {
            target.Howler.pause();
            if (target.Howler.ctx && target.Howler.ctx.state === 'running') {
              target.Howler.ctx.suspend();
            }
          }
        } catch(e) {}
        try {
          for (var i = 0; i < target.frames.length; i++) {
            pauseWindow(target.frames[i]);
          }
        } catch(e) {}
      }
      pauseWindow(window);
      return true;
    })();
""".trimIndent()

    val audioLifecycle = """
    (function() {
      if (window.__baAudioLifecycleInstalled) return;
      window.__baAudioLifecycleInstalled = true;

      function pauseForBackground() {
        if (document.hidden) { $pauseAudio }
      }

      function resumeHowler() {
        if (window.Howler && Howler.ctx && Howler.ctx.state === 'suspended') {
          try { Howler.ctx.resume(); } catch(e) {}
        }
      }

      document.addEventListener('visibilitychange', pauseForBackground, true);
      window.addEventListener('pagehide', pauseForBackground, true);
      document.addEventListener('touchstart', resumeHowler, true);
      document.addEventListener('mousedown', resumeHowler, true);
    })();
""".trimIndent()

    val speechPolyfill = """
    (() => {
      const bridge = window.BeastSpeech;
      if (window !== window.top || !bridge) return;

      const pending = new Map();
      let sequence = 0;
      const events = new EventTarget();
      function send(type, fields = {}) {
        bridge.postMessage(JSON.stringify({type, ...fields}));
      }

      function dispatch(utterance, name, event = {}) {
        const callback = utterance[name];
        if (typeof callback === 'function') {
          try { callback.call(utterance, event); } catch (_) {}
        }
      }

      bridge.onmessage = ({data}) => {
        const {id, type} = JSON.parse(data);
        const utterance = pending.get(id);
        if (!utterance) return;
        if (type !== 'start') pending.delete(id);
        if (type === 'start') dispatch(utterance, 'onstart');
        if (type === 'end') dispatch(utterance, 'onend');
        if (type === 'error') dispatch(utterance, 'onerror', {error: 'synthesis-failed'});
      };

      window.SpeechSynthesisUtterance = function(text = '') {
        this.text = text;
        this.lang = 'en-US';
        this.rate = this.pitch = this.volume = 1;
        this.onstart = this.onend = this.onerror = null;
      };

      const speechSynthesis = {
        get speaking() { return pending.size > 0; },
        pending: false,
        paused: false,
        addEventListener: events.addEventListener.bind(events),
        removeEventListener: events.removeEventListener.bind(events),
        dispatchEvent: events.dispatchEvent.bind(events),
        getVoices() {
          return [{name: 'Android TTS', lang: 'en-US', default: true, localService: true, voiceURI: 'Android TTS'}];
        },
        speak(utterance) {
          const id = ++sequence;
          pending.set(id, utterance);
          send('speak', {id, text: String(utterance.text || '')});
        },
        cancel() {
          pending.clear();
          send('cancel');
        },
        pause() {},
        resume() {}
      };
      Object.defineProperty(window, 'speechSynthesis', {configurable: true, value: speechSynthesis});

      send('connect');
      window.addEventListener('pagehide', () => {
        pending.clear();
        send('disconnect');
      });
      window.addEventListener('pageshow', () => send('connect'));
      setTimeout(() => events.dispatchEvent(new Event('voiceschanged')), 500);
    })();
""".trimIndent()
}
