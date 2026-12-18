const $ = (id) => document.getElementById(id);
let detalleCompleto = [];
let informeCompleto = "";

const fmt = (n, digits = 2) =>
  new Intl.NumberFormat("es-ES", { minimumFractionDigits: digits, maximumFractionDigits: digits }).format(n);

function parseDecimal(text) {
  if (typeof text === "number") return text;
  const clean = String(text ?? "").trim().replace(/\s/g, "").replace(/\.(?=\d{3}(?:[.,\s]|$))/g, "").replace(",", ".");
  if (!clean) return NaN;
  const value = Number(clean);
  return Number.isFinite(value) ? value : NaN;
}

function parseLine(line) {
  const delimiter = line.includes(";") ? ";" : line.includes("\t") ? "\t" : ",";
  const cells = [];
  let current = "";
  let quoted = false;
  for (let i = 0; i < line.length; i++) {
    const char = line[i];
    if (char === '"') {
      if (quoted && line[i + 1] === '"') { current += '"'; i++; }
      else quoted = !quoted;
    } else if (char === delimiter && !quoted) {
      cells.push(current.trim()); current = "";
    } else current += char;
  }
  cells.push(current.trim());
  return cells;
}

function normalizeHeader(text) {
  return String(text).normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase();
}

function parseDate(text) {
  const value = String(text).trim();
  let match = value.match(/^(\d{1,2})[/-](\d{1,2})[/-](\d{4})$/);
  if (match) return `${match[3]}-${match[2].padStart(2, "0")}-${match[1].padStart(2, "0")}`;
  match = value.match(/^(\d{4})[/-](\d{1,2})[/-](\d{1,2})$/);
  if (match) return `${match[1]}-${match[2].padStart(2, "0")}-${match[3].padStart(2, "0")}`;
  return null;
}

function parseHour(text) {
  const value = String(text).trim();
  const match = value.match(/^(\d{1,2})(?:[:.]00)?$/);
  if (!match) return null;
  const hour = Number(match[1]);
  return hour >= 0 && hour <= 23 ? hour : null;
}

function parseConsumption(text) {
  const lines = text.replace(/^\uFEFF/, "").split(/\r?\n/).filter((line) => line.trim());
  if (!lines.length) throw new Error("Añade o carga un CSV de consumos.");

  const first = parseLine(lines[0]);
  const headers = first.map(normalizeHeader);
  const fecha = headers.findIndex((h) =>
    (h.includes("fecha") && !h.includes("fecha_hora") && !h.includes("fechahora") && !h.includes("fecha hora"))
    || h === "dia" || h === "date");
  const hora = headers.findIndex((h) => h.includes("hora") || h === "hour");
  const consumo = headers.findIndex((h) => h.includes("consumo") || h.includes("kwh") || h.includes("energia"));
  const fechaHora = headers.findIndex((h) =>
    h.includes("fecha_hora") || h.includes("fecha hora") || h.includes("fechahora") || h.includes("datetime"));

  let start = 1;
  let indexes;
  if ((fecha >= 0 && hora >= 0 && consumo >= 0) || (fechaHora >= 0 && consumo >= 0)) {
    indexes = { fecha, hora, consumo, fechaHora };
  } else if (first.length >= 3) {
    indexes = { fecha: 0, hora: 1, consumo: 2, fechaHora: -1 }; start = 0;
  } else if (first.length >= 2) {
    indexes = { fecha: -1, hora: -1, consumo: 1, fechaHora: 0 }; start = 0;
  } else throw new Error("No se reconocen las columnas del CSV.");

  const records = [];
  const errors = [];
  const seen = new Map();
  for (let i = start; i < lines.length; i++) {
    const cells = parseLine(lines[i]);
    let date, hour;
    if (indexes.fechaHora >= 0) {
      const value = String(cells[indexes.fechaHora] ?? "").trim();
      const match = value.match(/^(\d{4})[-/](\d{1,2})[-/](\d{1,2})(?:T| )(\d{1,2})(?::(\d{2}))?(?:$|[:+Z-])/);
      if (!match) { errors.push(`Fila ${i + 1}: fecha y hora inválidas`); continue; }
      if (match[5] && match[5] !== "00") { errors.push(`Fila ${i + 1}: la hora debe ser exacta (00:00, 01:00...)`); continue; }
      date = `${match[1]}-${match[2].padStart(2, "0")}-${match[3].padStart(2, "0")}`;
      hour = Number(match[4]);
    } else {
      date = parseDate(cells[indexes.fecha]);
      hour = parseHour(cells[indexes.hora]);
    }
    const kwh = parseDecimal(cells[indexes.consumo]);
    if (!date || !/^\d{4}-\d{2}-\d{2}$/.test(date) || hour === null) {
      errors.push(`Fila ${i + 1}: fecha u hora inválidas`);
      continue;
    }
    if (!Number.isFinite(kwh) || kwh < 0) {
      errors.push(`Fila ${i + 1}: consumo no válido`);
      continue;
    }
    const key = `${date}|${hour}`;
    const occurrences = seen.get(key) ?? [];
    occurrences.push(kwh);
    seen.set(key, occurrences);
    records.push({ date, hour, kwh });
  }
  if (errors.length) throw new Error(errors.join("\n"));
  if (!records.length) throw new Error("No hay filas válidas de consumo.");
  const dates = [...new Set(records.map((r) => r.date))].sort();
  return { seen, dates, startDate: dates[0], endDate: dates.at(-1) };
}

const madridFormatter = new Intl.DateTimeFormat("en-CA", {
  timeZone: "Europe/Madrid", year: "numeric", month: "2-digit", day: "2-digit",
  hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23"
});

function madridParts(instant) {
  const parts = Object.fromEntries(madridFormatter.formatToParts(instant).map((p) => [p.type, p.value]));
  return { date: `${parts.year}-${parts.month}-${parts.day}`, hour: Number(parts.hour), minute: Number(parts.minute) };
}

function madridOffsetMs(instant) {
  const p = madridParts(instant);
  const represented = Date.UTC(Number(p.date.slice(0, 4)), Number(p.date.slice(5, 7)) - 1, Number(p.date.slice(8, 10)), p.hour, p.minute);
  return represented - instant.getTime();
}

function localWallToInstant(date, hour) {
  const [y, m, d] = date.split("-").map(Number);
  let instant = new Date(Date.UTC(y, m - 1, d, hour, 0, 0));
  for (let i = 0; i < 3; i++) instant = new Date(instant.getTime() - madridOffsetMs(instant));
  return instant;
}

function addDate(date, days) {
  const [y, m, d] = date.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10);
}

function hoursForPeriod(startDate, endDate) {
  const start = localWallToInstant(startDate, 0);
  const end = localWallToInstant(addDate(endDate, 1), 0);
  const hours = [];
  for (let cursor = start.getTime(); cursor < end.getTime(); cursor += 3600000) {
    const instant = new Date(cursor);
    const p = madridParts(instant);
    if (p.minute === 0) hours.push({ instant, date: p.date, hour: p.hour });
  }
  return hours;
}

async function loadEsios(startDate, endDate) {
  if (location.protocol === "file:") {
    throw new Error("Estás abriendo el HTML directamente. Inicia la web con «node server.js» y abre http://localhost:3000 para que el servidor pueda consultar ESIOS.");
  }
  const url = "/api/esios";
  let response;
  try {
    response = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ startDate, endDate: addDate(endDate, 1) })
    });
  } catch (error) {
    throw new Error(`No se pudo conectar con el servidor web local (${error.message}). Inicia «node server.js» en la carpeta del proyecto y abre http://localhost:3000.`);
  }
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new Error(data.error || data.message || `ESIOS respondió ${response.status}. Comprueba el token y el periodo.`);
  }
  const prices = new Map();
  for (const value of data.indicator?.values ?? []) {
    if (Number(value.geo_id) !== 8741) continue;
    const instant = new Date(value.datetime_utc).toISOString();
    prices.set(instant, Number(value.value) / 1000);
  }
  return prices;
}

function numberField(id) {
  const value = parseDecimal($(id).value);
  if (!Number.isFinite(value) || value < 0) throw new Error(`Revisa el campo «${$(id).closest("label").firstChild.textContent.trim()}».`);
  return value;
}

function round(value) {
  return Math.round((value + Number.EPSILON) * 100) / 100;
}

$("csvFile").addEventListener("change", async (event) => {
  const file = event.target.files[0];
  if (!file) return;
  try {
    $("consumos").value = await file.text();
    $("consumoInfo").textContent = `Archivo cargado: ${file.name}`;
  } catch (error) {
    $("errores").textContent = `No se pudo leer el archivo: ${error.message}`;
  }
});

$("csvFile").closest(".dropzone").addEventListener("dragover", (event) => {
  event.preventDefault();
  event.currentTarget.classList.add("drag-over");
});
$("csvFile").closest(".dropzone").addEventListener("dragleave", (event) => {
  event.currentTarget.classList.remove("drag-over");
});
$("csvFile").closest(".dropzone").addEventListener("drop", async (event) => {
  event.preventDefault();
  event.currentTarget.classList.remove("drag-over");
  const file = event.dataTransfer.files[0];
  if (!file) return;
  try {
    $("consumos").value = await file.text();
    $("consumoInfo").textContent = `Archivo cargado: ${file.name}`;
  } catch (error) {
    $("errores").textContent = `No se pudo leer el archivo: ${error.message}`;
  }
});

$("calcular").addEventListener("click", async () => {
  $("errores").textContent = "";
  $("errores").classList.remove("success");
  $("resultados").classList.add("hidden");
  $("calcular").disabled = true;
  $("calcular").querySelector("span:first-child").textContent = "Consultando precios oficiales…";
  try {
    const consumption = parseConsumption($("consumos").value);
    $("consumoInfo").textContent = `Periodo detectado: ${consumption.startDate} a ${consumption.endDate}`;

    const hours = hoursForPeriod(consumption.startDate, consumption.endDate);
    const prices = await loadEsios(consumption.startDate, consumption.endDate);
    const occurrence = new Map();
    const lines = [];
    const errors = [];
    let totalKwh = 0;
    let totalCost = 0;
    const daily = new Map();
    const hourly = new Map();

    for (const hour of hours) {
      const key = `${hour.date}|${hour.hour}`;
      const index = occurrence.get(key) ?? 0;
      const kwh = consumption.seen.get(key)?.[index];
      occurrence.set(key, index + 1);
      if (kwh === undefined) {
        errors.push(`${hour.date} ${String(hour.hour).padStart(2, "0")}:00: falta el consumo de esta hora`);
        continue;
      }
      const price = prices.get(hour.instant.toISOString());
      if (price === undefined) {
        errors.push(`${hour.date} ${String(hour.hour).padStart(2, "0")}:00: falta el precio PVPC`);
        continue;
      }
      const cost = kwh * price;
      totalKwh += kwh;
      totalCost += cost;
      lines.push({ date: hour.date, hour: hour.hour, utc: hour.instant.toISOString(), kwh, price, cost });
      const day = daily.get(hour.date) ?? { kwh: 0, cost: 0 };
      day.kwh += kwh;
      day.cost += cost;
      daily.set(hour.date, day);
      const hourTotal = hourly.get(hour.hour) ?? { kwh: 0, cost: 0 };
      hourTotal.kwh += kwh;
      hourTotal.cost += cost;
      hourly.set(hour.hour, hourTotal);
    }
    if (errors.length) throw new Error(errors.join("\n"));

    const dias = Math.round((Date.parse(addDate(consumption.endDate, 1)) - Date.parse(consumption.startDate)) / 86400000);
    const contrato = {
      potenciaPunta: numberField("potenciaPunta"),
      potenciaValle: numberField("potenciaValle"),
      precioPunta: numberField("precioPotenciaPunta"),
      precioValle: numberField("precioPotenciaValle"),
      bono: numberField("bonoSocial"),
      ieePct: numberField("impuestoPct"),
      ieeMin: numberField("impuestoMin"),
      alquilerMes: numberField("alquiler"),
      ivaPct: numberField("iva")
    };

    const energia = round(totalCost);
    const potencia = round((contrato.potenciaPunta * contrato.precioPunta + contrato.potenciaValle * contrato.precioValle) * dias);
    const bono = round(contrato.bono * dias);
    const alquiler = round(contrato.alquilerMes * 12 / 365 * dias);
    let impuesto = round((energia + potencia + bono) * contrato.ieePct / 100);
    const minimo = round(contrato.ieeMin * totalKwh / 1000);
    if (minimo > impuesto) impuesto = minimo;
    const baseIva = round(energia + potencia + bono + impuesto + alquiler);
    const iva = round(baseIva * contrato.ivaPct / 100);
    const total = round(baseIva + iva);

    $("total").textContent = `${fmt(total)} €`;
    $("consumoTotal").textContent = `${fmt(totalKwh, 3)} kWh`;
    $("energia").textContent = `${fmt(energia)} €`;
    $("precioMedio").textContent = averagePrice(totalCost, totalKwh);
    $("componentesFactura").innerHTML = [
      ["Energía", energia], ["Potencia", potencia], ["Bono social", bono],
      ["Impuesto eléctrico", impuesto], ["Alquiler contador", alquiler],
      ["Base imponible IVA", baseIva], ["IVA", iva], ["TOTAL", total]
    ].map(([label, amount]) => `<tr><td>${label}</td><td>${fmt(amount)} €</td></tr>`).join("");

    const minLine = lines.reduce((min, line) => line.price < min.price ? line : min, lines[0]);
    const maxLine = lines.reduce((max, line) => line.price > max.price ? line : max, lines[0]);
    const dailyEntries = [...daily.entries()].sort(([a], [b]) => a.localeCompare(b));
    const mostExpensiveDay = dailyEntries.reduce((best, item) => item[1].cost > best[1].cost ? item : best, dailyEntries[0]);
    const cheapestDay = dailyEntries.reduce((best, item) => item[1].cost < best[1].cost ? item : best, dailyEntries[0]);
    const average = totalKwh === 0 ? null : totalCost / totalKwh;
    const hourlyEntries = [...hourly.entries()].sort(([a], [b]) => a - b);
    const report = [
      `PERIODO ${consumption.startDate} a ${consumption.endDate}  (${lines.length} horas)`,
      `Consumo total: ${fmt(totalKwh, 3)} kWh`,
      `Coste energía: ${fmt(totalCost, 4)} €`,
      `Precio medio ponderado: ${average === null ? "—" : fmt(average, 5)} €/kWh`,
      `Precio PVPC mín: ${fmt(minLine.price, 5)} €/kWh (${minLine.date} ${String(minLine.hour).padStart(2, "0")}:00)`,
      `Precio PVPC máx: ${fmt(maxLine.price, 5)} €/kWh (${maxLine.date} ${String(maxLine.hour).padStart(2, "0")}:00)`,
      `Día de mayor coste: ${mostExpensiveDay[0]} (${fmt(mostExpensiveDay[1].cost, 4)} €)`,
      `Día de menor coste: ${cheapestDay[0]} (${fmt(cheapestDay[1].cost, 4)} €)`,
      "",
      "Desglose por día (kWh, €):",
      ...dailyEntries.map(([date, value]) => `  ${date} ${fmt(value.kwh, 3)} ${fmt(value.cost, 4)}`),
      "",
      "Desglose por hora del día, acumulado (kWh, €):",
      ...hourlyEntries.map(([hour, value]) => `  ${String(hour).padStart(2, "0")}:00 ${fmt(value.kwh, 3)} ${fmt(value.cost, 4)}`),
      "",
      "FACTURA",
      `  energía               ${fmt(energia)} €`,
      `  potencia              ${fmt(potencia)} €`,
      `  bono social           ${fmt(bono)} €`,
      `  impuesto eléctrico    ${fmt(impuesto)} €`,
      `  alquiler contador     ${fmt(alquiler)} €`,
      `  base IVA              ${fmt(baseIva)} €`,
      `  IVA                   ${fmt(iva)} €`,
      `  TOTAL                 ${fmt(total)} €`
    ];
    informeCompleto = report.join("\n");
    $("periodoResultado").textContent = `${consumption.startDate} — ${consumption.endDate}`;
    $("informe").textContent = informeCompleto;
    $("porDia").innerHTML = dailyEntries.map(([date, value]) =>
      `<tr><td>${date}</td><td>${fmt(value.kwh, 3)}</td><td>${fmt(value.cost, 4)} €</td></tr>`
    ).join("");
    $("porHora").innerHTML = hourlyEntries.map(([hour, value]) =>
      `<tr><td>${String(hour).padStart(2, "0")}:00</td><td>${fmt(value.kwh, 3)}</td><td>${fmt(value.cost, 4)} €</td></tr>`
    ).join("");
    detalleCompleto = lines;
    renderDetail("");
    renderBars("graficoDias", dailyEntries.map(([label, value]) => ({ label: label.slice(5), value: value.cost, title: `${label}: ${fmt(value.cost, 4)} €` })));
    renderBars("graficoHoras", hourlyEntries.map(([hour, value]) => ({ label: `${String(hour).padStart(2, "0")}h`, value: value.cost, title: `${String(hour).padStart(2, "0")}:00: ${fmt(value.cost, 4)} €` })));
    $("resultados").classList.remove("hidden");
    $("resultados").scrollIntoView({ behavior: "smooth", block: "start" });
  } catch (error) {
    $("errores").textContent = error.message;
  } finally {
    $("calcular").disabled = false;
    $("calcular").querySelector("span:first-child").textContent = "Calcular mi factura";
  }
});

function averagePrice(cost, kwh) {
  return kwh === 0 ? "—" : `${fmt(cost / kwh, 5)} €/kWh`;
}

function renderBars(id, entries) {
  const max = Math.max(...entries.map((entry) => entry.value), 0);
  $(id).innerHTML = entries.map((entry) => {
    const height = max === 0 ? 3 : Math.max(3, entry.value / max * 100);
    return `<div class="chart-column" title="${entry.title}"><div class="chart-bar-wrap"><div class="chart-bar" style="height:${height}%"></div></div><span class="chart-label">${entry.label}</span></div>`;
  }).join("");
}

function renderDetail(query) {
  const filter = query.trim().toLowerCase();
  $("detalle").innerHTML = detalleCompleto.filter((line) =>
    `${line.date} ${String(line.hour).padStart(2, "0")}:00 ${line.utc}`.toLowerCase().includes(filter)
  ).map((line) =>
    `<tr><td>${line.date} ${String(line.hour).padStart(2, "0")}:00</td><td>${line.utc}</td><td>${fmt(line.kwh, 3)} kWh</td><td>${fmt(line.price, 5)}</td><td>${fmt(line.cost, 4)} €</td></tr>`
  ).join("");
}

async function copyReport() {
  try {
    await navigator.clipboard.writeText(informeCompleto);
    $("errores").textContent = "Informe copiado al portapapeles.";
    $("errores").classList.add("success");
    window.setTimeout(() => $("errores").classList.remove("success"), 2500);
  } catch {
    $("errores").textContent = "No se pudo copiar el informe. Selecciónalo desde «Ver informe completo de terminal».";
  }
}

$("filtroDetalle").addEventListener("input", (event) => renderDetail(event.target.value));
$("copiarInforme").addEventListener("click", copyReport);
$("copiarInformeSecundario").addEventListener("click", copyReport);
$("descargarCsv").addEventListener("click", () => {
  const rows = [
    ["fecha_hora_local", "utc", "kwh", "precio_eur_kwh", "coste_eur"],
    ...detalleCompleto.map((line) => [`${line.date} ${String(line.hour).padStart(2, "0")}:00`, line.utc, line.kwh, line.price, line.cost])
  ];
  const csv = `\uFEFF${rows.map((row) => row.map((value) => `"${String(value).replace(/"/g, '""')}"`).join(";")).join("\n")}`;
  const url = URL.createObjectURL(new Blob([csv], { type: "text/csv;charset=utf-8" }));
  const link = document.createElement("a");
  link.href = url;
  link.download = "detalle_horario.csv";
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
});
