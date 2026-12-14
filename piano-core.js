/* ==========================================================================
   piano-core.js
   钢琴跟弹判定核心 —— 不依赖 DOM，可在浏览器与 Node 中运行。

   职责：
     1. 解析 MusicXML（.xml / .mxl 内的 xml）与标准 MIDI（.mid）
     2. 把音符整理成「事件」：同一时刻要按下的音组成一个和弦事件
     3. 跟弹判定引擎：命中 / 错音 / 漏音 / 跳过，并可限定小节范围反复练习
   ========================================================================== */
'use strict';

/* ---------------------------------------------------------------- 迷你 XML */
/* 自己写一个容错的 XML 词法器，避免依赖 DOMParser（Node 里没有），
   MusicXML 结构规整，这点代码足够可靠。 */

function decodeEntities(s) {
  if (s.indexOf('&') === -1) return s;
  return s.replace(/&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);/g, function (m, e) {
    if (e === 'amp') return '&';
    if (e === 'lt') return '<';
    if (e === 'gt') return '>';
    if (e === 'quot') return '"';
    if (e === 'apos') return "'";
    if (e[0] === '#') {
      var code = e[1] === 'x' || e[1] === 'X'
        ? parseInt(e.slice(2), 16)
        : parseInt(e.slice(1), 10);
      if (isFinite(code) && code >= 0 && code <= 0x10ffff) {
        try { return String.fromCodePoint(code); } catch (err) { return m; }
      }
    }
    return m;
  });
}

function findTagEnd(src, start) {
  var quote = null;
  for (var i = start + 1; i < src.length; i++) {
    var c = src[i];
    if (quote) {
      if (c === quote) quote = null;
    } else if (c === '"' || c === "'") {
      quote = c;
    } else if (c === '>') {
      return i;
    }
  }
  return src.length - 1;
}

function parseXml(src) {
  src = src.replace(/^﻿/, '');
  var root = { name: '#root', attrs: {}, children: [], text: '' };
  var stack = [root];
  var i = 0;
  var n = src.length;

  function top() { return stack[stack.length - 1]; }

  while (i < n) {
    var lt = src.indexOf('<', i);
    if (lt === -1) { top().text += decodeEntities(src.slice(i)); break; }
    if (lt > i) top().text += decodeEntities(src.slice(i, lt));

    if (src.startsWith('<!--', lt)) {
      var cend = src.indexOf('-->', lt);
      i = cend === -1 ? n : cend + 3;
      continue;
    }
    if (src.startsWith('<![CDATA[', lt)) {
      var dend = src.indexOf(']]>', lt);
      if (dend === -1) { top().text += src.slice(lt + 9); break; }
      top().text += src.slice(lt + 9, dend);
      i = dend + 3;
      continue;
    }
    if (src.startsWith('<?', lt)) {
      var pend = src.indexOf('?>', lt);
      i = pend === -1 ? n : pend + 2;
      continue;
    }
    if (src.startsWith('<!', lt)) {
      // DOCTYPE，可能带内部子集 [...]
      var j = lt + 2, depth = 0;
      while (j < n) {
        var ch = src[j];
        if (ch === '[') depth++;
        else if (ch === ']') depth--;
        else if (ch === '>' && depth <= 0) break;
        j++;
      }
      i = j + 1;
      continue;
    }

    var gt = findTagEnd(src, lt);
    var raw = src.slice(lt + 1, gt);
    i = gt + 1;

    if (raw[0] === '/') {
      var closeName = raw.slice(1).trim();
      for (var k = stack.length - 1; k > 0; k--) {
        if (stack[k].name === closeName) { stack.length = k; break; }
      }
      continue;
    }

    var selfClose = false;
    var body = raw;
    if (body.endsWith('/')) { selfClose = true; body = body.slice(0, -1); }

    var m = /^\s*([^\s/>]+)([\s\S]*)$/.exec(body);
    if (!m) continue;
    var node = { name: m[1], attrs: {}, children: [], text: '' };
    var attrRe = /([^\s=/]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g;
    var am;
    while ((am = attrRe.exec(m[2]))) {
      node.attrs[am[1]] = decodeEntities(am[2] !== undefined ? am[2] : am[3]);
    }
    top().children.push(node);
    if (!selfClose) stack.push(node);
  }
  return root;
}

function kid(node, name) {
  if (!node) return null;
  for (var i = 0; i < node.children.length; i++) {
    if (node.children[i].name === name) return node.children[i];
  }
  return null;
}
function kids(node, name) {
  if (!node) return [];
  return node.children.filter(function (c) { return c.name === name; });
}
function txt(node) { return node ? String(node.text).trim() : ''; }
function pathText() {
  var node = arguments[0];
  for (var i = 1; i < arguments.length; i++) {
    node = kid(node, arguments[i]);
    if (!node) return '';
  }
  return txt(node);
}

/* --------------------------------------------------------------- 音名工具 */

var STEP_SEMI = { C: 0, D: 2, E: 4, F: 5, G: 7, A: 9, B: 11 };
var NAMES = ['C', 'C#', 'D', 'D#', 'E', 'F', 'F#', 'G', 'G#', 'A', 'A#', 'B'];

function midiToName(midi) {
  var n = ((Math.round(midi) % 12) + 12) % 12;
  var oct = Math.floor(Math.round(midi) / 12) - 1;
  return NAMES[n] + oct;
}
function isBlackKey(midi) {
  var n = ((Math.round(midi) % 12) + 12) % 12;
  return n === 1 || n === 3 || n === 6 || n === 8 || n === 10;
}

/* ------------------------------------------------------------- MusicXML */

function parseMusicXML(src, options) {
  options = options || {};
  var root = parseXml(src);
  var doc = kid(root, 'score-partwise');
  if (!doc) {
    if (kid(root, 'score-timewise')) {
      throw new Error('这个 MusicXML 是 score-timewise 格式，当前版本只支持 partwise。用 MuseScore 打开后另存一次即可。');
    }
    throw new Error('没找到 <score-partwise>，这可能不是 MusicXML 文件。');
  }

  var title = pathText(doc, 'work', 'work-title') || pathText(doc, 'movement-title');
  var notes = [];
  var tempos = [];
  var timeSigs = [];
  var partNodes = kids(doc, 'part');

  if (!partNodes.length) throw new Error('谱子里没有任何声部（<part>）。');

  partNodes.forEach(function (part, partIndex) {
    var cursor = 0;          // 单位：divisions
    var divisions = 1;
    var seq = 0;

    kids(part, 'measure').forEach(function (measure) {
      var rawNo = measure.attrs.number;
      var parsedNo = parseInt(rawNo, 10);
      var measureNo = isFinite(parsedNo) ? parsedNo : seq + 1;
      seq++;

      var lastNoteStart = 0;
      var lastNoteDur = 0;

      measure.children.forEach(function (node) {
        if (node.name === 'attributes') {
          var d = kid(node, 'divisions');
          if (d) {
            var dv = parseFloat(txt(d));
            if (dv > 0) divisions = dv;
          }
          var t = kid(node, 'time');
          if (t) {
            var beatsN = parseFloat(txt(kid(t, 'beats')));
            var beatType = parseFloat(txt(kid(t, 'beat-type')));
            if (beatsN > 0 && beatType > 0) {
              timeSigs.push({ beats: cursor / divisions, num: beatsN, den: beatType });
            }
          }
          return;
        }

        if (node.name === 'backup') {
          cursor -= parseFloat(txt(kid(node, 'duration'))) || 0;
          return;
        }
        if (node.name === 'forward') {
          cursor += parseFloat(txt(kid(node, 'duration'))) || 0;
          return;
        }

        if (node.name === 'direction' || node.name === 'sound') {
          var sound = node.name === 'sound' ? node : kid(node, 'sound');
          var bpm = null;
          if (sound && sound.attrs.tempo) bpm = parseFloat(sound.attrs.tempo);
          if (!bpm) {
            var met = kid(node, 'metronome');
            if (met) {
              var pm = parseFloat(txt(kid(met, 'per-minute')));
              var unit = txt(kid(met, 'beat-unit'));
              var mult = unit === 'half' ? 2 : unit === 'eighth' ? 0.5
                : unit === 'whole' ? 4 : unit === '16th' ? 0.25 : 1;
              if (pm > 0) bpm = pm * mult;
            }
          }
          if (bpm > 0) tempos.push({ beats: cursor / divisions, bpm: bpm });
          return;
        }

        if (node.name !== 'note') return;

        var isChord = !!kid(node, 'chord');
        var isGrace = !!kid(node, 'grace');
        var isCue = !!kid(node, 'cue');
        var isRest = !!kid(node, 'rest');
        var durDiv = parseFloat(txt(kid(node, 'duration'))) || 0;

        var startDiv;
        if (isChord) {
          startDiv = lastNoteStart;
        } else {
          startDiv = cursor;
          cursor += isGrace ? 0 : durDiv;
          lastNoteStart = startDiv;
          lastNoteDur = durDiv;
        }
        if (isRest || isCue) return;

        var pitch = kid(node, 'pitch');
        if (!pitch) return;

        var step = txt(kid(pitch, 'step')).toUpperCase();
        var octave = parseInt(txt(kid(pitch, 'octave')), 10);
        var alter = parseFloat(txt(kid(pitch, 'alter'))) || 0;
        if (!(step in STEP_SEMI) || !isFinite(octave)) return;

        var midi = (octave + 1) * 12 + STEP_SEMI[step] + alter;
        if (midi < 0 || midi > 127) return;

        var voice = txt(kid(node, 'voice')) || '1';
        var staff = parseInt(txt(kid(node, 'staff')) || '1', 10) || 1;
        var tieTypes = kids(node, 'tie').map(function (t) { return t.attrs.type; });

        notes.push({
          midi: Math.round(midi),
          startBeats: startDiv / divisions,
          durBeats: (isChord ? (lastNoteDur || durDiv) : durDiv) / divisions,
          measure: measureNo,
          staff: staff,
          voice: voice,
          part: partIndex,
          grace: isGrace,
          tieStart: tieTypes.indexOf('start') !== -1,
          tieStop: tieTypes.indexOf('stop') !== -1
        });
      });
    });
  });

  if (!notes.length) throw new Error('谱子里没有读到任何音符。请确认文件不是空谱或只有休止符。');

  return finalize({
    title: title || options.fallbackTitle || '未命名乐谱',
    notes: notes,
    tempos: tempos,
    timeSigs: timeSigs,
    source: 'musicxml'
  });
}

/* ------------------------------------------------------------------ MIDI */

function parseMidi(buffer, options) {
  options = options || {};
  var data = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer);

  function u16(p) { return (data[p] << 8) | data[p + 1]; }
  function u32(p) {
    return ((data[p] << 24) | (data[p + 1] << 16) | (data[p + 2] << 8) | data[p + 3]) >>> 0;
  }
  function tag(p) {
    return String.fromCharCode(data[p], data[p + 1], data[p + 2], data[p + 3]);
  }
  function readVar(p, limit) {
    var value = 0, b, count = 0;
    do {
      if (p >= limit) return { value: value, next: p };
      b = data[p++];
      value = (value << 7) | (b & 0x7f);
      count++;
    } while ((b & 0x80) && count < 4);
    return { value: value, next: p };
  }

  if (data.length < 14 || tag(0) !== 'MThd') {
    throw new Error('这不是有效的 MIDI 文件（缺少 MThd 头）。');
  }
  var headerLen = u32(4);
  var division = u16(12);
  if (division & 0x8000) {
    throw new Error('这个 MIDI 用的是 SMPTE 时间格式，暂不支持。用打谱软件重新导出即可。');
  }
  if (!division) throw new Error('MIDI 文件的时间分辨率（division）为 0，无法解析。');

  var pos = 8 + headerLen;
  var tracks = [];
  while (pos + 8 <= data.length) {
    var id = tag(pos);
    var len = u32(pos + 4);
    var bodyStart = pos + 8;
    if (id === 'MTrk') tracks.push({ start: bodyStart, end: Math.min(bodyStart + len, data.length) });
    pos = bodyStart + len;
  }
  if (!tracks.length) throw new Error('MIDI 文件里没有音轨（MTrk）。');

  var tempoEvents = [];
  var timeSigs = [];
  var notes = [];

  tracks.forEach(function (tr, trackIndex) {
    var p = tr.start;
    var running = 0;
    var tick = 0;
    var active = {};
    var lastTick = 0;

    function closeNote(midi, atTick) {
      var queue = active[midi];
      if (!queue || !queue.length) return;
      var on = queue.shift();
      if (atTick > on.tick) {
        notes.push({
          midi: midi,
          startBeats: on.tick / division,
          durBeats: (atTick - on.tick) / division,
          measure: 0,
          staff: trackIndex,
          voice: String(trackIndex),
          part: trackIndex,
          track: trackIndex,
          grace: false,
          tieStart: false,
          tieStop: false
        });
      }
    }

    while (p < tr.end) {
      var delta = readVar(p, tr.end);
      tick += delta.value;
      p = delta.next;
      if (p >= tr.end) break;
      lastTick = tick;

      var status = data[p];
      if (status & 0x80) { p++; running = status; } else { status = running; }
      if (!status) break;

      if (status === 0xff) {
        var meta = data[p++];
        var lb = readVar(p, tr.end);
        var len2 = lb.value;
        p = lb.next;
        if (meta === 0x51 && len2 >= 3) {
          var us = (data[p] << 16) | (data[p + 1] << 8) | data[p + 2];
          if (us > 0) tempoEvents.push({ tick: tick, bpm: 60000000 / us });
        } else if (meta === 0x58 && len2 >= 2) {
          timeSigs.push({ tick: tick, num: data[p], den: Math.pow(2, data[p + 1]) });
        }
        p += len2;
        if (meta === 0x2f) break;
        continue;
      }

      if (status === 0xf0 || status === 0xf7) {
        var sl = readVar(p, tr.end);
        p = sl.next + sl.value;
        continue;
      }

      var type = status & 0xf0;
      if (type === 0x90) {
        var noteOn = data[p];
        var vel = data[p + 1];
        p += 2;
        if (vel > 0) {
          (active[noteOn] = active[noteOn] || []).push({ tick: tick, vel: vel });
        } else {
          closeNote(noteOn, tick);
        }
      } else if (type === 0x80) {
        var noteOff = data[p];
        p += 2;
        closeNote(noteOff, tick);
      } else if (type === 0xc0 || type === 0xd0) {
        p += 1;
      } else {
        p += 2;
      }
    }

    // 收尾：未关闭的音符按最后时刻结束
    Object.keys(active).forEach(function (k) {
      var queue = active[k];
      while (queue.length) closeNote(parseInt(k, 10), Math.max(lastTick, queue[0].tick + 1));
    });
  });

  if (!notes.length) throw new Error('MIDI 里没有音符事件。');

  var tempos = tempoEvents.map(function (t) { return { beats: t.tick / division, bpm: t.bpm }; });
  var sigs = timeSigs.map(function (t) { return { beats: t.tick / division, num: t.num, den: t.den }; });

  var score = finalize({
    title: options.fallbackTitle || '未命名乐谱',
    notes: notes,
    tempos: tempos,
    timeSigs: sigs,
    source: 'midi'
  });

  // MIDI 没有小节号，用拍号推算
  fillMidiMeasures(score);
  return score;
}

function fillMidiMeasures(score) {
  var sigs = score.timeSigs.slice().sort(function (a, b) { return a.beats - b.beats; });
  if (!sigs.length) sigs = [{ beats: 0, num: 4, den: 4 }];
  if (sigs[0].beats > 0) sigs.unshift({ beats: 0, num: sigs[0].num, den: sigs[0].den });

  var starts = [];
  var beat = 0;
  var guard = 0;
  while (beat <= score.endBeats + 0.001 && guard++ < 20000) {
    starts.push(beat);
    var cur = sigs[0];
    for (var i = 0; i < sigs.length; i++) {
      if (sigs[i].beats <= beat + 1e-9) cur = sigs[i];
    }
    var lenBeats = cur.num * (4 / cur.den);
    if (!(lenBeats > 0)) lenBeats = 4;
    beat += lenBeats;
  }

  score.measureStarts = starts;
  score.measureCount = starts.length;
  score.events.forEach(function (ev) {
    var idx = 0;
    for (var i = 0; i < starts.length; i++) {
      if (starts[i] <= ev.beats + 1e-9) idx = i; else break;
    }
    ev.measure = idx + 1;
    ev.notes.forEach(function (n) { if (!n.measure) n.measure = idx + 1; });
  });
}

/* ------------------------------------------------------ 组装成统一乐谱 */

function mergeTies(notes) {
  var sorted = notes.slice().sort(function (a, b) {
    return a.startBeats - b.startBeats || a.midi - b.midi;
  });
  var open = {};
  var keep = [];
  sorted.forEach(function (n) {
    var key = n.part + '|' + n.voice + '|' + n.midi;
    var prev = open[key];
    if (n.tieStop && prev && Math.abs(prev.startBeats + prev.durBeats - n.startBeats) < 1e-6) {
      prev.durBeats += n.durBeats;
      if (n.tieStart) open[key] = prev;
      else delete open[key];
      return;
    }
    keep.push(n);
    if (n.tieStart) open[key] = n;
    else delete open[key];
  });
  return keep;
}

function buildTempoMap(tempos) {
  var list = (tempos || [])
    .filter(function (t) { return t && isFinite(t.beats) && isFinite(t.bpm) && t.bpm > 0; })
    .sort(function (a, b) { return a.beats - b.beats; });

  var out = [];
  list.forEach(function (t) {
    var beat = Math.max(0, t.beats);
    if (out.length && Math.abs(out[out.length - 1].beats - beat) < 1e-9) out[out.length - 1] = { beats: beat, bpm: t.bpm };
    else out.push({ beats: beat, bpm: t.bpm });
  });
  if (!out.length) out.push({ beats: 0, bpm: 120 });
  else if (out[0].beats > 0) out.unshift({ beats: 0, bpm: out[0].bpm });
  return out;
}

function secAtBeats(beats, map) {
  var sec = 0;
  for (var i = 0; i < map.length; i++) {
    var a = map[i];
    var nextBeat = i + 1 < map.length ? map[i + 1].beats : Infinity;
    if (beats <= a.beats) return sec;
    var upto = Math.min(beats, nextBeat);
    sec += (upto - a.beats) * (60 / a.bpm);
    if (beats <= nextBeat) return sec;
  }
  return sec;
}

function finalize(raw) {
  var notes = mergeTies(raw.notes).filter(function (n) { return !n.grace; });

  if (!notes.length) throw new Error('剔除装饰音后没有可判定的音符。');

  var minMidi = 127, maxMidi = 0, endBeats = 0;
  notes.forEach(function (n) {
    if (n.midi < minMidi) minMidi = n.midi;
    if (n.midi > maxMidi) maxMidi = n.midi;
    var end = n.startBeats + Math.max(n.durBeats, 0);
    if (end > endBeats) endBeats = end;
  });

  var tempos = buildTempoMap(raw.tempos);

  var groups = {};
  notes.forEach(function (n) {
    var key = n.startBeats.toFixed(6);
    if (!groups[key]) {
      groups[key] = {
        beats: n.startBeats,
        notes: [],
        midis: [],
        measure: n.measure,
        durBeats: 0,
        staffs: {}
      };
    }
    var g = groups[key];
    g.notes.push(n);
    g.staffs[n.staff] = true;
    if (n.midi > 0 && g.midis.indexOf(n.midi) === -1) g.midis.push(n.midi);
    g.durBeats = Math.max(g.durBeats, n.durBeats);
    if (n.measure != null) {
      if (g.measure == null) g.measure = n.measure;
      else g.measure = Math.min(g.measure, n.measure);
    }
  });

  var events = Object.keys(groups).map(function (k) { return groups[k]; })
    .filter(function (g) { return g.midis.length > 0; })
    .sort(function (a, b) { return a.beats - b.beats; });

  if (!events.length) throw new Error('没有可判定的和弦事件。');

  events.forEach(function (ev, i) {
    ev.index = i;
    ev.sec = secAtBeats(ev.beats, tempos);
    ev.beatGap = i + 1 < events.length
      ? Math.max(events[i + 1].beats - ev.beats, 0.0001)
      : Math.max(ev.durBeats, 0.25);
    ev.midis.sort(function (a, b) { return a - b; });
  });

  var staffKeys = Object.keys(events.reduce(function (acc, ev) {
    Object.keys(ev.staffs).forEach(function (s) { acc[s] = 1; });
    return acc;
  }, {})).map(Number).sort();

  var measures = events.map(function (e) { return e.measure; }).filter(function (m) { return m != null; });
  var measureMin = measures.length ? Math.min.apply(null, measures) : 1;
  var measureMax = measures.length ? Math.max.apply(null, measures) : 1;

  return {
    title: raw.title,
    source: raw.source,
    notes: notes,
    events: events,
    tempos: tempos,
    timeSigs: raw.timeSigs || [],
    measureStarts: null,
    minMidi: minMidi,
    maxMidi: maxMidi,
    endBeats: endBeats,
    endSec: secAtBeats(endBeats, tempos),
    staves: staffKeys,
    measureMin: measureMin,
    measureMax: measureMax,
    noteCount: notes.length
  };
}

/* ------------------------------------------------------- 按手拆分 / 筛选 */

function applyHand(score, hand) {
  if (!score || !hand || hand === 'all') return score;
  var staves = score.staves;
  if (!staves || staves.length < 2) return score;

  var target = hand === 'left' ? staves[1] : staves[0];
  var filtered = score.notes.filter(function (n) { return n.staff === target; });
  if (!filtered.length) return score;

  return finalize({
    title: score.title,
    source: score.source,
    notes: filtered,
    tempos: score.tempos.map(function (t) { return { beats: t.beats, bpm: t.bpm }; }),
    timeSigs: score.timeSigs
  });
}

/* ============================================================ 判定引擎 */

function Coach(score, options) {
  options = options || {};
  this.score = score;
  this.lookahead = options.lookahead || 6;
  this.strict = options.strict !== false;
  this.range = { from: 0, to: Math.max(0, score.events.length - 1) };
  this.passes = 0;
  this.bestAccuracy = 0;
  this.setRange(this.range.from, this.range.to);
}

Coach.prototype.setRange = function (fromIdx, toIdx) {
  var events = this.score.events;
  fromIdx = Math.max(0, Math.min(fromIdx | 0, events.length - 1));
  toIdx = Math.max(fromIdx, Math.min(toIdx | 0, events.length - 1));
  this.range = { from: fromIdx, to: toIdx };
  this.active = events.slice(fromIdx, toIdx + 1);
  this.reset();
};

Coach.prototype.reset = function () {
  var self = this;
  this.active.forEach(function (ev, i) {
    ev._remaining = new Set(ev.midis);
    ev._status = 'pending';
    ev._hits = 0;
    ev._hitTime = null;
    ev._localIndex = i;
  });
  this.p = 0;
  this.started = false;
  this.t0 = null;
  this.lastNoteTime = null;
  this.stats = { correct: 0, wrong: 0, missed: 0, extra: 0, total: 0, jumps: 0 };
  this.timeline = [];     // {index, time, beats}
  this.finished = false;
  this.active.forEach(function (ev) { self.stats.total += ev.midis.length; });
  return this;
};

Coach.prototype.isComplete = function () {
  return this.p >= this.active.length;
};

Coach.prototype.currentEvent = function () {
  return this.p < this.active.length ? this.active[this.p] : null;
};

Coach.prototype.advance = function () {
  while (this.p < this.active.length && this.active[this.p]._status === 'hit') this.p++;
  if (this.p >= this.active.length) this.finished = true;
};

Coach.prototype.markHit = function (ev, midi, time) {
  if (!ev._remaining.has(midi)) return false;
  ev._remaining.delete(midi);
  ev._hits++;
  this.stats.correct++;
  if (ev._hitTime == null) ev._hitTime = time;
  if (ev._remaining.size === 0) ev._status = 'hit';
  else ev._status = 'partial';
  return true;
};

Coach.prototype.markMissed = function (ev) {
  if (ev._status === 'hit' || ev._status === 'missed') return;
  this.stats.missed += ev._remaining.size;
  ev._missedList = ev.midis.filter(function (m) { return ev._remaining.has(m); });
  ev._remaining.clear();
  ev._status = 'missed';
};

/**
 * 收到一个琴键按下事件。
 * @returns {{type:'hit'|'jump'|'wrong'|'extra'|'done', midi:number, event?:object}}
 */
Coach.prototype.noteOn = function (midi, time) {
  midi = Math.round(midi);
  if (time == null) time = Date.now();

  if (this.finished) {
    this.stats.extra++;
    if (this.strict) this.stats.wrong++;
    return { type: 'extra', midi: midi };
  }
  if (!this.started) {
    this.started = true;
    this.t0 = time;
  }
  this.lastNoteTime = time;

  var p = this.p;
  var cur = this.active[p];

  if (cur && cur._remaining.has(midi)) {
    this.markHit(cur, midi, time);
    this.timeline.push({ index: cur._localIndex, time: time, beats: cur.beats });
    if (cur._remaining.size === 0) this.advance();
    return { type: 'hit', midi: midi, event: cur };
  }

  // 允许跳：往后找还有没有这个音（漏弹了中间的东西 / 手误跳小节）
  var limit = Math.min(this.active.length, p + 1 + this.lookahead);
  for (var q = p + 1; q < limit; q++) {
    if (this.active[q]._remaining.has(midi)) {
      var skipped = 0;
      for (var r = p; r < q; r++) {
        if (this.active[r]._status !== 'hit') { this.markMissed(this.active[r]); skipped++; }
      }
      var target = this.active[q];
      this.markHit(target, midi, time);
      this.p = q;
      this.timeline.push({ index: target._localIndex, time: time, beats: target.beats });
      if (target._remaining.size === 0) this.advance();
      this.stats.jumps++;
      return { type: 'jump', midi: midi, event: target, skipped: skipped };
    }
  }

  this.stats.extra++;
  if (this.strict) this.stats.wrong++;
  if (cur) cur._wrong = (cur._wrong || 0) + 1;
  return { type: 'wrong', midi: midi, event: cur || null };
};

/** 手动跳过当前事件（卡住时用） */
Coach.prototype.skipCurrent = function () {
  if (this.finished) return;
  var ev = this.active[this.p];
  if (!ev) return;
  this.markMissed(ev);
  this.p++;
  this.advance();
};

/** 跳过到指定小节起点 */
Coach.prototype.jumpToMeasure = function (measure) {
  for (var i = 0; i < this.active.length; i++) {
    if (this.active[i].measure >= measure) {
      for (var r = this.p; r < i; r++) this.markMissed(this.active[r]);
      this.p = i;
      return;
    }
  }
};

Coach.prototype.progress = function () {
  if (!this.active.length) return 0;
  return Math.min(1, this.p / this.active.length);
};

/** 节奏稳定性：把用户的实际节奏按整体速度缩放后再比 */
Coach.prototype.rhythm = function () {
  var tl = this.timeline;
  if (tl.length < 4) return null;

  var userSpan = tl[tl.length - 1].time - tl[0].time;
  var beatSpan = tl[tl.length - 1].beats - tl[0].beats;
  if (!(userSpan > 0) || !(beatSpan > 0)) return null;

  var msPerBeat = userSpan / beatSpan;
  var errs = [];
  for (var i = 1; i < tl.length; i++) {
    var dt = tl[i].time - tl[i - 1].time;
    var db = tl[i].beats - tl[i - 1].beats;
    if (db <= 0) continue;
    errs.push(Math.abs(dt - db * msPerBeat));
  }
  if (!errs.length) return null;

  errs.sort(function (a, b) { return a - b; });
  var median = errs[Math.floor(errs.length / 2)];
  var mean = errs.reduce(function (s, v) { return s + v; }, 0) / errs.length;

  return {
    bpm: Math.round(60000 / msPerBeat),
    driftMs: Math.round(mean),
    medianMs: Math.round(median),
    samples: errs.length
  };
};

Coach.prototype.report = function () {
  var self = this;
  var byMeasure = {};
  this.active.forEach(function (ev) {
    var key = ev.measure != null ? ev.measure : '?';
    if (!byMeasure[key]) byMeasure[key] = { measure: key, total: 0, correct: 0, wrong: 0, missed: 0 };
    var m = byMeasure[key];
    m.total += ev.midis.length;
    m.correct += ev._hits;
    m.missed += (ev._missedList ? ev._missedList.length : 0);
    m.wrong += ev._wrong || 0;
  });

  var accuracy = this.stats.total
    ? Math.max(0, Math.round((this.stats.correct / this.stats.total) * 100))
    : 0;

  var weakest = Object.keys(byMeasure).map(function (k) { return byMeasure[k]; })
    .filter(function (m) { return m.total > 0; })
    .map(function (m) {
      m.rate = Math.round((m.correct - m.wrong * 0.5) / m.total * 100);
      return m;
    })
    .sort(function (a, b) { return a.rate - b.rate; })
    .slice(0, 5);

  return {
    stats: this.stats,
    accuracy: accuracy,
    rhythm: this.rhythm(),
    byMeasure: byMeasure,
    weakest: weakest,
    finished: this.finished,
    progress: this.progress(),
    passed: accuracy >= (this.passThreshold || 90)
  };
};

Coach.prototype.passResult = function () {
  var r = this.report();
  this.passes++;
  if (r.accuracy > this.bestAccuracy) this.bestAccuracy = r.accuracy;
  return r;
};

/* ------------------------------------------------------------- 导出 */

var PianoCore = {
  parseXml: parseXml,
  parseMusicXML: parseMusicXML,
  parseMidi: parseMidi,
  applyHand: applyHand,
  Coach: Coach,
  midiToName: midiToName,
  isBlackKey: isBlackKey,
  secAtBeats: secAtBeats
};

if (typeof module !== 'undefined' && module.exports) {
  module.exports = PianoCore;
} else if (typeof window !== 'undefined') {
  window.PianoCore = PianoCore;
}
