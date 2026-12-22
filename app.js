/* Calculadora PVPC 2.0TD - cálculo local en el navegador. */
(() => {
  const $ = (id) => document.getElementById(id);

  let detalleCompleto = [];
  let informeCompleto = "";
  let preciosCargados = null; // Map utcISO -> eur/kWh
  let preciosFuente = "";
  let consumoParseado = null;

  const fmt = (n, digits = 2) =>
    new Intl.NumberFormat("es-ES", { minimumFractionDigits: digits, maximumFractionDigits: digits }).format(n);
  const fmtEur = (n, digits = 2) => `${fmt(n, digits)} €`;
  const fmtKwh = (n, digits = 3) => `${fmt(n, digits)} kWh`;

  function setError(msg, kind = "error") {
    const el = $("errores");
    el.textContent = msg || "";
    el.className = "error " + (msg ? (kind === "success" ? "success" : kind === "warn" ? "warn" : "show") : "");
  }

  function parseDecimal(text) {
    if (typeof text === "number") return Number.isFinite(text) ? text : NaN;
    let clean = String(text ?? "").trim().replace(/\s/g, "").replace(/€/g, "");
    if (!clean) return NaN;
    // formato es: 1.234,56 o 1234,56 o 1,23 o 1.23
    const hasComma = clean.includes(",");
    const hasDot = clean.includes(".");
    if (hasComma && hasDot) {
      // el último separador es el decimal
      if (clean.lastIndexOf(",") > clean.lastIndexOf(".")) {
        clean = clean.replace(/\./g, "").replace(",", ".");
      } else {
        clean = clean.replace(/,/g, "");
      }
    } else if (hasComma) {
      clean = clean.replace(/\./g, "").replace(",", ".");
    } else {
      // solo punto: podría ser miles o decimal. Si hay un solo punto y 3 decimales exactos al final y hay más dígitos antes, ambiguo.
      // Para kWh/precios usamos punto decimal. Dejamos tal cual.
    }
    const value = Number(clean);
    return Number.isFinite(value) ? value : NaN;
  }

  function numberField(id) {
    const value = parseDecimal($(id).value);
    if (!Number.isFinite(value) || value < 0) {
      const label = $(id).closest("label")?.childNodes[0]?.textContent?.trim() || id;
      throw new Error(`El campo "${label}" no tiene un número válido.`);
    }
    return value;
  }

  function parseLine(line) {
    // Detecta delimitador: tab > ; > , (pero cuidado con coma decimal)
    let delimiter = ",";
    if (line.includes("\t")) delimiter = "\t";
    else if (line.includes(";")) delimiter = ";";
    else if (line.includes(",")) {
      // Puede ser CSV con coma decimal y separador ; ya descartado. Si hay coma y también ISO datetimes, es separador.
      // Contamos comas: si parece "fecha,numero" son 2 campos.
      delimiter = ",";
    }
    const cells = [];
    let current = "";
    let quoted = false;
    for (let i = 0; i < line.length; i++) {
      const char = line[i];
      if (char === '"') {
        if (quoted && line[i + 1] === '"') { current += '"'; i++; }
        else quoted = !quoted;
      } else if (char === delimiter && !quoted) {
        cells.push(current.trim());
        current = "";
      } else {
        current += char;
      }
    }
    cells.push(current.trim());
    return { cells, delimiter };
  }

  function isHeader(cells) {
    return cells.some((c) => /fecha|date|hora|time|consumo|kwh|energ/i.test(c));
  }

  function findColumn(cells, patterns) {
    for (let i = 0; i < cells.length; i++) {
      const c = cells[i].toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "");
      if (patterns.some((p) => c.includes(p))) return i;
    }
    return -1;
  }

  function detectColumns(headerCells) {
    const norm = headerCells.map((c) => c.toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "").trim());
    const idxFechaHora = norm.findIndex((c) => (c.includes("fecha") && c.includes("hora")) || c.includes("datetime") || c === "fecha_hora" || c === "timestamp");
    const idxFecha = norm.findIndex((c) => c.includes("fecha") || c === "date" || c.includes("dia"));
    const idxHora = norm.findIndex((c) => c === "hora" || c === "hour" || c.includes("hora"));
    const idxKwh = norm.findIndex((c) => c.includes("consumo") || c.includes("kwh") || c.includes("energia") || c.includes("energy") || c.includes("valor"));
    return { idxFechaHora, idxFecha: idxFecha !== idxFechaHora ? idxFecha : -1, idxHora: idxHora !== idxFechaHora ? idxHora : -1, idxKwh };
  }

  function parseDateParts(text) {
    const clean = String(text ?? "").trim();
    let m = clean.match(/^(\d{4})-(\d{2})-(\d{2})$/);
    if (m) return { year: +m[1], month: +m[2], day: +m[3] };
    m = clean.match(/^(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{4})$/);
    if (m) return { year: +m[3], month: +m[2], day: +m[1] };
    m = clean.match(/^(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{2})$/);
    if (m) return { year: 2000 + (+m[3]), month: +m[2], day: +m[1] };
    return null;
  }

  function parseDate(text) {
    const p = parseDateParts(text);
    if (!p) return null;
    const d = new Date(Date.UTC(p.year, p.month - 1, p.day));
    if (d.getUTCFullYear() !== p.year || d.getUTCMonth() !== p.month - 1 || d.getUTCDate() !== p.day) return null;
    return `${p.year}-${String(p.month).padStart(2, "0")}-${String(p.day).padStart(2, "0")}`;
  }

  function parseDateTime(text) {
    const clean = String(text ?? "").trim();
    // ISO con offset: 2026-01-01T00:00:00+01:00 o con espacio
    let m = clean.match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?(?:Z|([+-])(\d{2}):?(\d{2}))?$/);
    if (m) {
      const year = +m[1], month = +m[2], day = +m[3], hour = +m[4], minute = +m[5], second = +(m[6] || 0);
      const date = `${year}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
      const dt = new Date(Date.UTC(year, month - 1, day));
      if (dt.getUTCFullYear() !== year || dt.getUTCMonth() !== month - 1 || dt.getUTCDate() !== day) return null;
      if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59) return null;
      // Si trae offset, convertimos a hora local peninsular? No: para PVPC lo que importa es la hora local.
      // La ESIOS devuelve por hora local; el CSV de ejemplo trae "2026-01-01T00:00:00+01:00" que ya es hora local.
      // Usamos la hora tal cual como hora local.
      return { date, hour, minute, second };
    }
    // dd/mm/yyyy HH:mm
    m = clean.match(/^(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{2,4})[ T](\d{1,2}):(\d{2})(?::(\d{2}))?$/);
    if (m) {
      const year = m[3].length === 2 ? 2000 + (+m[3]) : +m[3];
      const month = +m[2], day = +m[1], hour = +m[4], minute = +m[5], second = +(m[6] || 0);
      const date = parseDate(`${day}/${month}/${year}`);
      if (!date) return null;
      if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null;
      return { date, hour, minute, second };
    }
    return null;
  }

  function parseHour(text) {
    const clean = String(text ?? "").trim();
    const m = clean.match(/^(\d{1,2})(?::(\d{2}))?(?::(\d{2}))?$/);
    if (!m) {
      // Rango "00:00-01:00" o "1-2"
      const r = clean.match(/^(\d{1,2})(?::\d{2})?\s*[-–]\s*(\d{1,2})(?::\d{2})?$/);
      if (r) { const h = +r[1]; return (h >= 0 && h <= 23) ? { hour: h, minute: 0 } : null; }
      // decimal excel
      const n = Number(clean.replace(",", "."));
      if (Number.isFinite(n) && n >= 0 && n < 1) {
        const total = Math.round(n * 24 * 60);
        return { hour: Math.floor(total / 60) % 24, minute: total % 60 };
      }
      return null;
    }
    const hour = +m[1];
    const minute = m[2] != null ? +m[2] : 0;
    const second = m[3] != null ? +m[3] : 0;
    if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || second !== 0) return null;
    return { hour, minute };
  }

  function keyOf(date, hour) {
    return `${date}T${String(hour).padStart(2, "0")}:00`;
  }

  function parseConsumption(text) {
    const raw = String(text ?? "").replace(/^\uFEFF/, "");
    // Detectar contenido claramente no CSV (binario/PDF)
    const weird = (raw.match(/[\x00-\x08\x0B\x0C\x0E-\x1F]/g) || []).length;
    if (weird > 0) {
      throw new Error(
        "El archivo no parece un CSV de texto.\n\n" +
        "Formato esperado (ejemplo):\n" +
        "fecha_hora,consumo_kwh\n" +
        "2026-01-01T00:00:00+01:00,0.21\n" +
        "2026-01-01T01:00:00+01:00,0.16\n\n" +
        "Guarda/exporta tus consumos como CSV y vuelve a subirlo."
      );
    }
    const rawLines = raw.split(/\r?\n/);
    const lines = rawLines.map((l) => l.trim()).filter((l) => l.length > 0);
    if (lines.length === 0) throw new Error(
      "No hay datos de consumo.\n\nCómo debe ser el CSV:\n" +
      "fecha_hora,consumo_kwh\n2026-01-01T00:00:00+01:00,0.21\n2026-01-01T01:00:00+01:00,0.16"
    );

    // detectar cabecera y delimitador
    let header = null;
    let headerIndex = -1;
    let delimiter = ";";
    for (let i = 0; i < Math.min(lines.length, 10); i++) {
      const parsed = parseLine(lines[i]);
      delimiter = parsed.delimiter;
      if (isHeader(parsed.cells)) { header = parsed.cells; headerIndex = i; break; }
    }

    // Si no hay cabecera, intentamos detectar por contenido
    let cols = { idxFechaHora: -1, idxFecha: -1, idxHora: -1, idxKwh: -1 };
    if (header) {
      cols = detectColumns(header);
    }

    const rows = [];
    const errors = [];
    for (let i = 0; i < lines.length; i++) {
      if (i === headerIndex) continue;
      const { cells } = parseLine(lines[i]);
      if (cells.length === 0 || cells.every((c) => !c)) continue;
      // saltar líneas que parecen metadata
      if (!header && isHeader(cells)) continue;

      // Auto-detectar columnas si no hay cabecera
      let c = { ...cols };
      if (!header && c.idxKwh === -1) {
        // Heurística: buscar celda con fecha ISO/datetime y celda numérica
        let dateIdx = -1, kwhIdx = -1, hourIdx = -1;
        for (let j = 0; j < cells.length; j++) {
          if (dateIdx === -1 && parseDateTime(cells[j])) { dateIdx = j; continue; }
          if (dateIdx === -1 && parseDate(cells[j])) { dateIdx = j; continue; }
        }
        for (let j = 0; j < cells.length; j++) {
          if (j === dateIdx) continue;
          if (dateIdx !== -1 && hourIdx === -1 && parseHour(cells[j]) && !parseDate(cells[j]) && !parseDateTime(cells[j])) { hourIdx = j; continue; }
        }
        for (let j = cells.length - 1; j >= 0; j--) {
          if (j === dateIdx || j === hourIdx) continue;
          const n = parseDecimal(cells[j]);
          if (Number.isFinite(n)) { kwhIdx = j; break; }
        }
        if (dateIdx >= 0 && kwhIdx >= 0) {
          // determinar si la fecha ya incluye hora
          const dt = parseDateTime(cells[dateIdx]);
          if (dt) { c.idxFechaHora = dateIdx; c.idxKwh = kwhIdx; }
          else { c.idxFecha = dateIdx; c.idxHora = hourIdx; c.idxKwh = kwhIdx; }
        }
      }

      // Si aún no sabemos, intentar con posiciones típicas
      if (c.idxKwh === -1) {
        if (cells.length >= 2) {
          const dt = parseDateTime(cells[0]);
          if (dt) { c.idxFechaHora = 0; c.idxKwh = 1; }
          else if (parseDate(cells[0]) && cells.length >= 3) { c.idxFecha = 0; c.idxHora = 1; c.idxKwh = 2; }
          else if (parseDate(cells[0]) && cells.length === 2) { c.idxFechaHora = 0; c.idxKwh = 1; }
        }
      }

      if (c.idxKwh === -1 || (c.idxFechaHora === -1 && c.idxFecha === -1)) {
        if (cells.some((x) => x.length > 0)) {
          if (rows.length > 0) {
            errors.push(`Línea ${i + 1}: no se pudo interpretar (${lines[i].slice(0, 60)}).`);
          } else {
            // antes de encontrar datos, puede ser preámbulo; lo ignoramos
          }
        }
        continue;
      }

      let date, hour, minute = 0;
      if (c.idxFechaHora >= 0) {
        const dt = parseDateTime(cells[c.idxFechaHora]);
        if (!dt) {
          // quizá solo fecha
          const d = parseDate(cells[c.idxFechaHora]);
          if (!d) { errors.push(`Línea ${i + 1}: fecha/hora inválida "${cells[c.idxFechaHora]}".`); continue; }
          date = d; hour = 0;
        } else {
          date = dt.date; hour = dt.hour; minute = dt.minute;
          if (dt.second !== 0) { errors.push(`Línea ${i + 1}: la hora debe ser exacta o en cuartos de hora (ejemplo: 00:00, 00:15, 00:30, 00:45).`); continue; }
        }
      } else {
        date = parseDate(cells[c.idxFecha]);
        if (!date) { errors.push(`Línea ${i + 1}: fecha inválida "${cells[c.idxFecha]}". Formato esperado: 2026-01-01 o 01/01/2026.`); continue; }
        const h = parseHour(cells[c.idxHora]);
        if (!h) { errors.push(`Línea ${i + 1}: hora inválida "${cells[c.idxHora]}". Formato esperado: 0-23 o 00:00.`); continue; }
        hour = h.hour; minute = h.minute;
      }

      const kwh = parseDecimal(cells[c.idxKwh]);
      if (!Number.isFinite(kwh)) { errors.push(`Línea ${i + 1}: consumo no numérico "${cells[c.idxKwh]}". Debe ser un número (ejemplo: 0,21 o 0.21).`); continue; }
      if (kwh < 0) { errors.push(`Línea ${i + 1}: consumo negativo (${cells[c.idxKwh]}). El consumo debe ser 0 o mayor.`); continue; }
      if (minute !== 0 && minute !== 15 && minute !== 30 && minute !== 45) {
        errors.push(`Línea ${i + 1}: minuto no válido (${minute}). Usa horas exactas (00:00) o cuartos de hora (00:15, 00:30, 00:45).`);
        continue;
      }

      rows.push({ date, hour, minute, kwh, line: i + 1 });
    }

    if (errors.length) {
      const max = 8;
      const shown = errors.slice(0, max);
      if (errors.length > max) shown.push(`... y ${errors.length - max} errores más.`);
      shown.push("");
      shown.push("Formato esperado (ejemplo):");
      shown.push("fecha_hora,consumo_kwh");
      shown.push("2026-01-01T00:00:00+01:00,0.21");
      shown.push("2026-01-01T01:00:00+01:00,0.16");
      shown.push("También vale: fecha;hora;consumo_kwh (separado por ; , o tabulador).");
      throw new Error("No se pudo leer el CSV:\n" + shown.join("\n"));
    }
    if (rows.length === 0) {
      const primera = lines[0] ? lines[0].slice(0, 100) : "(vacío)";
      throw new Error(
        "No se encontró ningún registro de consumo en el archivo.\n\n" +
        "Primera línea leída: " + primera + "\n\n" +
        "Formato esperado (ejemplo):\n" +
        "fecha_hora,consumo_kwh\n" +
        "2026-01-01T00:00:00+01:00,0.21\n" +
        "2026-01-01T01:00:00+01:00,0.16\n\n" +
        "También vale:\n" +
        "fecha;hora;consumo_kwh\n" +
        "01/01/2026;00:00;0,21\n\n" +
        "Revisa que el archivo sea el CSV correcto (no un PDF, ni una imagen, ni otro tipo de archivo)."
      );
    }

    // Agrupar por hora (suma cuartos de hora)
    const grouped = new Map();
    const seenExact = new Set();
    let hasQuarters = rows.some((r) => r.minute !== 0);
    for (const r of rows) {
      const exactKey = `${r.date}T${String(r.hour).padStart(2, "0")}:${String(r.minute).padStart(2, "0")}`;
      if (seenExact.has(exactKey)) throw new Error(`Registro duplicado: ${r.date} ${String(r.hour).padStart(2,"0")}:${String(r.minute).padStart(2,"0")}.`);
      seenExact.add(exactKey);
      const hourKey = keyOf(r.date, r.hour);
      grouped.set(hourKey, (grouped.get(hourKey) || 0) + r.kwh);
    }

    // ordenar
    const entries = [...grouped.entries()].sort((a, b) => a[0].localeCompare(b[0]));
    const byHour = new Map(entries);
    const dates = entries.map(([k]) => k.slice(0, 10));
    const startDate = dates[0];
    const endDate = dates[dates.length - 1];

    return { byHour, startDate, endDate, count: entries.length, rowsCount: rows.length, hasQuarters };
  }

  function madridOffsetMinutes(utcDate) {
    const parts = new Intl.DateTimeFormat("en-GB", {
      timeZone: "Europe/Madrid",
      timeZoneName: "shortOffset",
      year: "numeric", month: "2-digit", day: "2-digit",
      hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23",
    }).formatToParts(utcDate);
    const tz = parts.find((p) => p.type === "timeZoneName")?.value || "GMT+0";
    const m = tz.match(/GMT([+-])(\d{1,2})(?::?(\d{2}))?/i);
    if (!m) return 0;
    const sign = m[1] === "-" ? -1 : 1;
    return sign * ((+m[2]) * 60 + (+(m[3] || 0)));
  }

  function madridLocalParts(utcDate) {
    const parts = new Intl.DateTimeFormat("en-CA", {
      timeZone: "Europe/Madrid",
      year: "numeric", month: "2-digit", day: "2-digit",
      hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23",
    }).formatToParts(utcDate);
    const get = (type) => parts.find((p) => p.type === type)?.value;
    return {
      date: `${get("year")}-${get("month")}-${get("day")}`,
      hour: Number(get("hour")),
    };
  }

  function addDays(dateStr, days) {
    const d = new Date(dateStr + "T00:00:00Z");
    d.setUTCDate(d.getUTCDate() + days);
    return d.toISOString().slice(0, 10);
  }

  function hoursForPeriod(startDate, endDate) {
    const start = new Date(`${startDate}T00:00:00Z`);
    const end = new Date(`${addDays(endDate, 1)}T00:00:00Z`);
    const slots = [];
    // empezamos 3h antes por seguridad DST
    for (let ms = start.getTime() - 3 * 3600000; ms < end.getTime() + 3 * 3600000; ms += 3600000) {
      const utc = new Date(ms);
      const local = madridLocalParts(utc);
      if (local.date < startDate || local.date > endDate) continue;
      slots.push({ ...local, instant: utc });
    }
    const expected = new Map();
    // ordenar por instante
    slots.sort((a, b) => a.instant - b.instant);
    const out = [];
    const seen = new Set();
    for (const s of slots) {
      const k = `${s.date}|${s.hour}|${s.instant.toISOString()}`;
      if (seen.has(k)) continue;
      seen.add(k);
      out.push(s);
    }
    // Validación básica de DST se delega al cruce real
    return out;
  }

  async function loadDemoPrices() {
    const demo = window.PRECIOS_DEMO;
    if (!demo || !demo.prices) throw new Error("No se encontraron los precios de ejemplo (precios-demo.js).");
    const map = new Map(Object.entries(demo.prices));
    return { map, source: demo.source || "Precios de ejemplo incluidos" };
  }

  async function loadPricesFromFile(file) {
    const text = await file.text();
    const trimmed = text.trim();
    if (!trimmed) throw new Error("El archivo de precios está vacío.");
    // JSON?
    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
      const data = JSON.parse(trimmed);
      return pricesFromJson(data, file.name);
    }
    // CSV
    return pricesFromCsv(trimmed, file.name);
  }

  function pricesFromJson(data, name) {
    const map = new Map();
    let source = `Archivo: ${name}`;
    if (Array.isArray(data)) {
      for (const item of data) {
        const utc = item.utc || item.datetime_utc || item.datetime || item.fecha_utc || item.instant;
        const price = item.precio_eur_kwh ?? item.precio ?? item.price ?? item.value;
        if (utc && price != null) {
          const iso = toUtcIso(String(utc));
          const n = parseDecimal(price);
          if (iso && Number.isFinite(n)) map.set(iso, normalizePrice(n));
        }
      }
    } else if (data && typeof data === "object") {
      source = data.source || source;
      const prices = data.prices || data.values || data;
      if (Array.isArray(prices)) return pricesFromJson(prices, name);
      for (const [k, v] of Object.entries(prices)) {
        if (k === "source" || k === "unit" || k === "indicator" || k === "geo_id") continue;
        const iso = toUtcIso(k);
        const n = parseDecimal(v);
        if (iso && Number.isFinite(n)) map.set(iso, normalizePrice(n));
      }
    }
    if (map.size === 0) throw new Error("No se encontraron precios válidos en el JSON.");
    return { map, source };
  }

  function pricesFromCsv(text, name) {
    const lines = text.replace(/^\uFEFF/, "").split(/\r?\n/).filter((l) => l.trim());
    if (lines.length < 2) throw new Error("El CSV de precios no tiene datos.");
    const first = parseLine(lines[0]);
    const header = first.cells.map((c) => c.toLowerCase().trim());
    const hasHeader = header.some((c) => /fecha|date|hora|time|utc|precio|price|valor|value/.test(c));
    let idxUtc = 0, idxPrice = 1;
    if (hasHeader) {
      idxUtc = header.findIndex((c) => /utc|datetime|fecha_hora|instant|fecha/.test(c));
      idxPrice = header.findIndex((c) => /precio|price|valor|value|eur/.test(c));
      if (idxUtc < 0) idxUtc = 0;
      if (idxPrice < 0) idxPrice = header.length - 1;
    }
    const map = new Map();
    for (let i = hasHeader ? 1 : 0; i < lines.length; i++) {
      const { cells } = parseLine(lines[i]);
      if (cells.length < 2) continue;
      const iso = toUtcIso(cells[idxUtc]);
      const n = parseDecimal(cells[idxPrice]);
      if (iso && Number.isFinite(n)) map.set(iso, normalizePrice(n));
    }
    if (map.size === 0) throw new Error("No se encontraron precios válidos en el CSV.");
    return { map, source: `Archivo: ${name}` };
  }

  function toUtcIso(value) {
    const v = String(value || "").trim();
    if (!v) return null;
    // Ya es ISO UTC
    if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(v)) return v;
    // ISO con offset
    const d = new Date(v);
    if (!Number.isNaN(d.getTime()) && /Z|[+-]\d{2}:?\d{2}$/.test(v)) return d.toISOString().replace(".000Z", "Z");
    // formato dd/mm/yyyy HH:MM
    const m = v.match(/^(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{4})[ T](\d{2}):(\d{2})/);
    if (m) {
      // ambiguo sin zona; lo tratamos como UTC solo si lo parece. Mejor no adivinar.
      return null;
    }
    return null;
  }

  function normalizePrice(n) {
    // Si viene en €/MWh (valores típicos > 2), convertir. Si ya es €/kWh, dejar.
    if (n > 2) return n / 1000;
    return n;
  }



  function getSelectedSource() {
    const checked = document.querySelector('input[name="priceSource"]:checked');
    return checked ? checked.value : "demo";
  }

  function updateSourceUI() {
    const source = getSelectedSource();
    document.querySelectorAll(".source-option").forEach((el) => {
      el.classList.toggle("active", el.dataset.source === source);
    });
    $("panelFile").classList.toggle("hidden", source !== "file");
    updatePriceStatus();
  }

  function updatePriceStatus() {
    const source = getSelectedSource();
    const el = $("priceStatusText");
    const box = $("priceStatus");
    box.className = "warning";
    if (source === "demo") {
      const demo = window.PRECIOS_DEMO;
      const n = demo?.prices ? Object.keys(demo.prices).length : 0;
      el.textContent = n ? `Listo: precios PVPC incluidos para enero 2026 (${n} horas). Funciona sin internet.` : "No se han cargado los precios de ejemplo.";
      box.classList.add(n ? "ok" : "warnbox");
    } else {
      if (preciosCargados && preciosFuente) {
        el.textContent = `Archivo cargado: ${preciosFuente} (${preciosCargados.size} horas).`;
        box.classList.add("ok");
      } else {
        el.textContent = "Sube un archivo JSON o CSV con los precios horarios.";
        box.classList.add("warnbox");
      }
    }
  }

  async function getPricesForPeriod(startDate, endDate) {
    const source = getSelectedSource();
    if (source === "demo") {
      const { map, source: src } = await loadDemoPrices();
      return { map, source: src };
    }
    if (!preciosCargados) throw new Error("Selecciona un archivo de precios o usa la opción \"Precios incluidos\".");
    return { map: preciosCargados, source: preciosFuente || "Archivo de precios" };
  }

  function setLoading(loading) {
    const btn = $("calcular");
    btn.disabled = loading;
    btn.classList.toggle("loading", loading);
    btn.querySelector(".btn-text").textContent = loading ? "Calculando..." : "Calcular mi factura";
  }

  function renderConsumoStatus(consumo) {
    if (!consumo) {
      $("chipRegistrosText").textContent = "Ningún archivo cargado";
      $("chipPeriodoText").textContent = "Periodo pendiente";
      $("chipRegistros").classList.remove("ok");
      $("chipPeriodo").classList.remove("ok");
      return;
    }
    $("chipRegistrosText").textContent = `${consumo.rowsCount} filas leídas · ${consumo.count} horas${consumo.hasQuarters ? " (agregadas desde cuartos)" : ""}`;
    $("chipPeriodoText").textContent = `${consumo.startDate} → ${consumo.endDate}`;
    $("chipRegistros").classList.add("ok");
    $("chipPeriodo").classList.add("ok");
  }

  function loadConsumoFromText(text, name) {
    try {
      consumoParseado = parseConsumption(text);
      renderConsumoStatus(consumoParseado);
      $("consumoInfo").textContent = name
        ? `Archivo cargado: ${name}. Periodo detectado: ${consumoParseado.startDate} a ${consumoParseado.endDate} (${consumoParseado.count} horas).`
        : `Periodo detectado: ${consumoParseado.startDate} a ${consumoParseado.endDate} (${consumoParseado.count} horas).`;
      setError("");
      // auto-avisar si no es enero 2026 y está en modo demo
      if (getSelectedSource() === "demo") {
        const inDemo = consumoParseado.startDate >= "2026-01-01" && consumoParseado.endDate <= "2026-01-31";
        if (!inDemo) {
          $("priceStatusText").textContent = `Los precios incluidos son de enero 2026, pero tu CSV es de ${consumoParseado.startDate} a ${consumoParseado.endDate}. Usa la opción "Cargar archivo de precios" para otro periodo.`;
          $("priceStatus").className = "warning warnbox";
        } else {
          updatePriceStatus();
        }
      }
      return true;
    } catch (e) {
      consumoParseado = null;
      renderConsumoStatus(null);
      $("consumoInfo").textContent = name ? `Archivo: ${name}` : "Revisa el formato del CSV.";
      setError(e.message);
      return false;
    }
  }

  async function handleCsvFile(file) {
    if (!file) return;
    $("dropFileName").textContent = file.name;
    try {
      const text = await file.text();
      $("consumos").value = text;
      loadConsumoFromText(text, file.name);
    } catch (e) {
      setError(`No se pudo leer el archivo: ${e.message}`);
    }
  }

  function round2(n) { return Math.round((n + Number.EPSILON) * 100) / 100; }

  function renderBars(id, entries) {
    const max = Math.max(...entries.map((e) => e.value), 0);
    $(id).innerHTML = entries.map((e) => {
      const h = max === 0 ? 4 : Math.max(4, (e.value / max) * 100);
      return `<div class="chart-column" title="${escapeHtml(e.title)}">
        <div class="chart-bar-wrap"><div class="chart-bar" style="height:${h}%"></div></div>
        <span class="chart-label">${escapeHtml(e.label)}</span>
      </div>`;
    }).join("");
  }

  function escapeHtml(s) {
    return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
  }

  function renderDetail(filter) {
    const q = (filter || "").trim().toLowerCase();
    const rows = detalleCompleto.filter((l) => {
      if (!q) return true;
      const hay = `${l.date} ${String(l.hour).padStart(2,"0")}:00 ${l.utc}`.toLowerCase();
      return hay.includes(q);
    });
    $("detalle").innerHTML = rows.map((l) =>
      `<tr>
        <td>${l.date} ${String(l.hour).padStart(2, "0")}:00</td>
        <td class="muted-cell">${l.utc}</td>
        <td>${fmt(l.kwh, 3)}</td>
        <td>${fmt(l.price, 6)}</td>
        <td>${fmt(l.cost, 4)}</td>
      </tr>`
    ).join("") || `<tr><td colspan="5" class="empty-row">No hay filas que coincidan con "${escapeHtml(q)}".</td></tr>`;
  }

  function buildReport({ startDate, endDate, lines, totalKwh, totalCost, minLine, maxLine, avg, bestDay, worstDay, dailyEntries, hourlyEntries, factura, fuente }) {
    const out = [];
    out.push("CALCULADORA PVPC 2.0TD");
    out.push("========================================");
    out.push(`Periodo: ${startDate} a ${endDate} (${lines.length} horas)`);
    out.push(`Fuente precios: ${fuente}`);
    out.push("");
    out.push(`Consumo total:      ${fmt(totalKwh, 3)} kWh`);
    out.push(`Coste energía:      ${fmt(totalCost, 4)} € (PVPC hora a hora)`);
    out.push(`Precio medio:       ${avg == null ? "—" : fmt(avg, 6) + " €/kWh"}`);
    out.push(`Precio mínimo:      ${fmt(minLine.price, 6)} €/kWh (${minLine.date} ${String(minLine.hour).padStart(2,"0")}:00)`);
    out.push(`Precio máximo:      ${fmt(maxLine.price, 6)} €/kWh (${maxLine.date} ${String(maxLine.hour).padStart(2,"0")}:00)`);
    out.push(`Día más barato:     ${bestDay[0]} (${fmt(bestDay[1].cost, 4)} €)`);
    out.push(`Día más caro:       ${worstDay[0]} (${fmt(worstDay[1].cost, 4)} €)`);
    out.push("");
    out.push("FACTURA ESTIMADA");
    out.push("----------------------------------------");
    for (const [label, val] of factura.rows) {
      out.push(`  ${label.padEnd(24)} ${fmt(val, 2).padStart(10)} €`);
    }
    out.push("----------------------------------------");
    out.push(`  ${"TOTAL ESTIMADO".padEnd(24)} ${fmt(factura.total, 2).padStart(10)} €`);
    out.push("");
    out.push("DESGLOSE POR DÍA (kWh, €)");
    for (const [d, v] of dailyEntries) out.push(`  ${d}  ${fmt(v.kwh,3).padStart(10)} kWh  ${fmt(v.cost,4).padStart(10)} €`);
    out.push("");
    out.push("DESGLOSE POR HORA (acumulado periodo)");
    for (const [h, v] of hourlyEntries) out.push(`  ${String(h).padStart(2,"0")}:00  ${fmt(v.kwh,3).padStart(10)} kWh  ${fmt(v.cost,4).padStart(10)} €`);
    return out.join("\n");
  }

  async function calcular() {
    setError("");
    $("resultados").classList.add("hidden");
    setLoading(true);

    try {
      // 1) Consumo
      const text = $("consumos").value;
      if (!text.trim()) throw new Error("Sube un CSV de consumos o pega los datos antes de calcular.");
      const consumo = parseConsumption(text);
      consumoParseado = consumo;
      renderConsumoStatus(consumo);

      // 2) Precios
      const { map: prices, source } = await getPricesForPeriod(consumo.startDate, consumo.endDate);

      // 3) Cruce hora a hora
      const hours = hoursForPeriod(consumo.startDate, consumo.endDate);
      const used = new Map(); // key date|hour -> count used
      const lines = [];
      const missingPrice = [];
      const missingConsumption = [];
      let totalKwh = 0;
      let totalCost = 0;
      const daily = new Map();
      const hourly = new Map();

      for (const slot of hours) {
        const key = keyOf(slot.date, slot.hour);
        const usedCount = used.get(key) || 0;
        // Para horas repetidas (DST octubre) esperamos que existan 2 registros
        // pero en el CSV agregado por hora solo hay 1. Manejamos por ocurrencia.
        const hasConsumption = consumo.byHour.has(key);
        // contamos cuántas veces aparece este slot local
        // Para DST: si hay dos slots misma hora local, necesitamos dos consumos; nuestro CSV trae 1 por hora.
        // Detectamos duplicado de slot local
        const slotKey = `${slot.date}|${slot.hour}`;
        const slotCount = hours.filter((h) => h.date === slot.date && h.hour === slot.hour).length;
        const consumptionCount = 1; // agregado por hora
        const kwh = consumo.byHour.get(key);

        if (kwh === undefined) {
          // Solo reportar si no es una hora repetida ya contada
          if (usedCount === 0) missingConsumption.push(`${slot.date} ${String(slot.hour).padStart(2,"0")}:00`);
          used.set(key, usedCount + 1);
          continue;
        }
        // Si es la segunda aparición de una hora DST y solo tenemos 1 consumo, saltamos la segunda
        if (usedCount >= 1 && slotCount > 1 && consumptionCount === 1) {
          // ya usamos el consumo de esta hora en la primera aparición
          // No lo duplicamos ni lo marcamos como falta: el CSV horario tiene 1 valor para esa hora.
          continue;
        }

        const utcIso = slot.instant.toISOString().replace(".000Z", "Z");
        let price = prices.get(utcIso);
        if (price === undefined) {
          // intentar sin normalizar
          price = prices.get(slot.instant.toISOString());
        }
        if (price === undefined) {
          missingPrice.push(`${slot.date} ${String(slot.hour).padStart(2,"0")}:00 (UTC ${utcIso})`);
          used.set(key, usedCount + 1);
          continue;
        }

        const cost = kwh * price;
        totalKwh += kwh;
        totalCost += cost;
        lines.push({ date: slot.date, hour: slot.hour, utc: utcIso, kwh, price, cost });

        const day = daily.get(slot.date) || { kwh: 0, cost: 0 };
        day.kwh += kwh; day.cost += cost; daily.set(slot.date, day);
        const hr = hourly.get(slot.hour) || { kwh: 0, cost: 0 };
        hr.kwh += kwh; hr.cost += cost; hourly.set(slot.hour, hr);
        used.set(key, usedCount + 1);
      }

      // Verificar que no quedaron consumos sin casar
      for (const [key, kwh] of consumo.byHour.entries()) {
        const [date, h] = key.split("T");
        const hour = Number(h.slice(0,2));
        const wasUsed = lines.some((l) => l.date === date && l.hour === hour);
        if (!wasUsed) {
          // puede ser hora que no existe en calendario DST (marzo) o fuera de rango
          const exists = hours.some((s) => s.date === date && s.hour === hour);
          if (!exists) missingConsumption.push(`${date} ${String(hour).padStart(2,"0")}:00 (hora no válida en el calendario local)`);
        }
      }

      // Errores de cruce
      const errs = [];
      if (missingPrice.length) {
        const show = missingPrice.slice(0, 10);
        errs.push(`Faltan precios PVPC para ${missingPrice.length} hora(s):\n- ${show.join("\n- ")}${missingPrice.length > 10 ? `\n- ... y ${missingPrice.length - 10} más` : ""}`);
        if (getSelectedSource() === "demo") {
          errs.push("Los precios incluidos solo cubren enero 2026. Si tu CSV es de otro mes, usa la opción \"Cargar archivo de precios\".");
        }
      }
      if (missingConsumption.length) {
        const show = missingConsumption.slice(0, 10);
        errs.push(`Faltan consumos para ${missingConsumption.length} hora(s):\n- ${show.join("\n- ")}${missingConsumption.length > 10 ? `\n- ... y ${missingConsumption.length - 10} más` : ""}`);
      }
      if (errs.length) throw new Error(errs.join("\n\n"));
      if (lines.length === 0) throw new Error("No se pudo calcular ningún cruce consumo/precio.");

      // 4) Factura
      const contrato = {
        potenciaPunta: numberField("potenciaPunta"),
        potenciaValle: numberField("potenciaValle"),
        precioPunta: numberField("precioPotenciaPunta"),
        precioValle: numberField("precioPotenciaValle"),
        bono: numberField("bonoSocial"),
        ieePct: numberField("impuestoPct"),
        ieeMin: numberField("impuestoMin"),
        alquilerMes: numberField("alquiler"),
        ivaPct: numberField("iva"),
      };
      const dias = Math.max(1, Math.round((new Date(addDays(consumo.endDate,1) + "T00:00:00Z") - new Date(consumo.startDate + "T00:00:00Z")) / 86400000));
      const energia = round2(totalCost);
      const potencia = round2((contrato.potenciaPunta * contrato.precioPunta + contrato.potenciaValle * contrato.precioValle) * dias);
      const bono = round2(contrato.bono * dias);
      const alquiler = round2(contrato.alquilerMes * 12 / 365 * dias);
      const ieeBase = energia + potencia + bono;
      const ieeMinimo = round2(contrato.ieeMin * totalKwh / 1000);
      let impuesto = round2(ieeBase * contrato.ieePct / 100);
      if (impuesto < ieeMinimo) impuesto = ieeMinimo;
      const baseIva = round2(energia + potencia + bono + impuesto + alquiler);
      const iva = round2(baseIva * contrato.ivaPct / 100);
      const total = round2(baseIva + iva);

      // 5) Render
      const avg = totalKwh === 0 ? null : totalCost / totalKwh;
      const minLine = lines.reduce((a, b) => b.price < a.price ? b : a, lines[0]);
      const maxLine = lines.reduce((a, b) => b.price > a.price ? b : a, lines[0]);
      const dailyEntries = [...daily.entries()].sort((a,b) => a[0].localeCompare(b[0]));
      const hourlyEntries = [...Array(24).keys()].map((h) => [h, hourly.get(h) || {kwh:0,cost:0}]);
      const bestDay = dailyEntries.reduce((a,b) => b[1].cost < a[1].cost ? b : a, dailyEntries[0]);
      const worstDay = dailyEntries.reduce((a,b) => b[1].cost > a[1].cost ? b : a, dailyEntries[0]);

      $("total").textContent = fmtEur(total);
      $("totalSub").textContent = `IVA incluido · ${dias} días`;
      $("consumoTotal").textContent = fmtKwh(totalKwh, 3);
      $("consumoHoras").textContent = `${lines.length} horas cruzadas`;
      $("energia").textContent = fmtEur(energia);
      $("precioMedio").textContent = avg == null ? "—" : `${fmt(avg, 5)} €/kWh`;
      $("precioMinMax").textContent = `min ${fmt(minLine.price,5)} · máx ${fmt(maxLine.price,5)}`;

      const facturaRows = [
        ["Energía (PVPC)", energia],
        ["Potencia", potencia],
        ["Bono social / financiación", bono],
        ["Impuesto eléctrico", impuesto],
        ["Alquiler contador", alquiler],
        ["Base imponible IVA", baseIva],
        ["IVA", iva],
      ];
      $("componentesFactura").innerHTML = facturaRows.map(([label, val], i) =>
        `<tr class="${i === facturaRows.length - 1 ? 'row-sep' : ''}"><td>${escapeHtml(label)}</td><td class="num">${fmt(val, 2)} €</td></tr>`
      ).join("") + `<tr class="row-total"><td>TOTAL ESTIMADO</td><td class="num">${fmt(total, 2)} €</td></tr>`;

      $("periodoResultado").textContent = `${consumo.startDate} a ${consumo.endDate} · ${lines.length} horas · Fuente: ${source}`;
      $("diasCount").textContent = `${dailyEntries.length} días`;

      renderBars("graficoDias", dailyEntries.map(([d, v]) => ({
        label: d.slice(5),
        value: v.cost,
        title: `${d}: ${fmt(v.cost, 4)} € (${fmt(v.kwh,2)} kWh)`
      })));
      renderBars("graficoHoras", hourlyEntries.map(([h, v]) => ({
        label: `${String(h).padStart(2,"0")}`,
        value: v.cost,
        title: `${String(h).padStart(2,"0")}:00 · ${fmt(v.cost,4)} € · ${fmt(v.kwh,2)} kWh`
      })));

      $("porDia").innerHTML = dailyEntries.map(([d, v]) =>
        `<tr><td>${d}</td><td class="num">${fmt(v.kwh, 3)}</td><td class="num">${fmt(v.cost, 4)}</td></tr>`
      ).join("");

      detalleCompleto = lines;
      renderDetail($("filtroDetalle").value);

      informeCompleto = buildReport({
        startDate: consumo.startDate, endDate: consumo.endDate,
        lines, totalKwh, totalCost, minLine, maxLine, avg, bestDay, worstDay,
        dailyEntries, hourlyEntries,
        factura: { rows: facturaRows, total },
        fuente: source
      });
      $("informe").textContent = informeCompleto;

      $("resultados").classList.remove("hidden");
      $("resultados").scrollIntoView({ behavior: "smooth", block: "start" });
      setError("Cálculo completado correctamente.", "success");
      setTimeout(() => { if ($("errores").classList.contains("success")) setError(""); }, 2500);
    } catch (e) {
      console.error(e);
      setError(e.message || String(e));
    } finally {
      setLoading(false);
    }
  }

  // --- Eventos ---
  $("calcular").addEventListener("click", calcular);

  $("csvFile").addEventListener("change", async (e) => {
    const file = e.target.files && e.target.files[0];
    await handleCsvFile(file);
  });

  // drag & drop
  const dz = $("dropzone");
  dz.addEventListener("dragover", (e) => { e.preventDefault(); dz.classList.add("drag-over"); });
  dz.addEventListener("dragleave", () => dz.classList.remove("drag-over"));
  dz.addEventListener("drop", async (e) => {
    e.preventDefault();
    dz.classList.remove("drag-over");
    const file = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
    if (file) await handleCsvFile(file);
  });

  // pegar/editar textarea: parse en vivo con debounce
  let debounce = null;
  $("consumos").addEventListener("input", () => {
    clearTimeout(debounce);
    debounce = setTimeout(() => {
      const text = $("consumos").value;
      if (text.trim()) loadConsumoFromText(text, null);
      else { consumoParseado = null; renderConsumoStatus(null); $("consumoInfo").textContent = "Consejo: puedes usar consumo-ejemplo-enero-2026.csv incluido en la carpeta."; }
    }, 350);
  });

  // price source
  document.querySelectorAll('input[name="priceSource"]').forEach((r) => {
    r.addEventListener("change", updateSourceUI);
  });

  $("pricesFile").addEventListener("change", async (e) => {
    const file = e.target.files && e.target.files[0];
    if (!file) return;
    try {
      const { map, source } = await loadPricesFromFile(file);
      preciosCargados = map;
      preciosFuente = source;
      $("pricesFileInfo").textContent = `Cargado: ${file.name} (${map.size} horas de precio).`;
      updatePriceStatus();
      setError("");
    } catch (err) {
      preciosCargados = null;
      preciosFuente = "";
      $("pricesFileInfo").textContent = "No se pudo cargar el archivo de precios.";
      updatePriceStatus();
      setError(err.message);
    }
  });

  $("filtroDetalle").addEventListener("input", (e) => renderDetail(e.target.value));

  async function copyReport() {
    if (!informeCompleto) return;
    try {
      await navigator.clipboard.writeText(informeCompleto);
      setError("Informe copiado al portapapeles.", "success");
      setTimeout(() => { if ($("errores").classList.contains("success")) setError(""); }, 2000);
    } catch {
      // fallback
      const ta = document.createElement("textarea");
      ta.value = informeCompleto; document.body.appendChild(ta); ta.select();
      try { document.execCommand("copy"); setError("Informe copiado al portapapeles.", "success"); }
      catch { setError("No se pudo copiar. Puedes seleccionarlo desde \"Ver informe completo\"."); }
      document.body.removeChild(ta);
    }
  }
  $("copiarInforme").addEventListener("click", copyReport);
  $("copiarInformeSecundario").addEventListener("click", copyReport);

  $("descargarCsv").addEventListener("click", () => {
    if (!detalleCompleto.length) return;
    const rows = [
      ["fecha_hora_local", "utc", "kwh", "precio_eur_kwh", "coste_eur"],
      ...detalleCompleto.map((l) => [`${l.date} ${String(l.hour).padStart(2,"0")}:00`, l.utc, l.kwh, l.price, l.cost])
    ];
    const csv = "\uFEFF" + rows.map((r) => r.map((v) => `"${String(v).replace(/"/g, '""')}"`).join(";")).join("\n");
    const blob = new Blob([csv], { type: "text/csv;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url; a.download = "detalle_horario.csv"; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  });

  // Init
  updateSourceUI();
  renderConsumoStatus(null);

  const btnEjemplo = $("cargarEjemplo");
  if (btnEjemplo) {
    btnEjemplo.addEventListener("click", () => {
      if (window.EJEMPLO_CSV) {
        $("consumos").value = window.EJEMPLO_CSV;
        $("dropFileName").textContent = "consumo-ejemplo-enero-2026.csv";
        loadConsumoFromText(window.EJEMPLO_CSV, "consumo-ejemplo-enero-2026.csv");
        $("consumos").scrollIntoView({ behavior: "smooth", block: "center" });
      } else {
        $("csvFile").click();
      }
    });
  }

  // Si el usuario ya tiene texto (por cache del navegador), parsearlo.
  if ($("consumos").value.trim()) loadConsumoFromText($("consumos").value, null);
})();
