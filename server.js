const http = require("node:http");
const fs = require("node:fs");
const path = require("node:path");

const port = Number(process.env.PORT || 3000);
const root = __dirname;
const args = process.argv.slice(2);
const tokenArg = args.find((arg) => arg.startsWith("--token="));
const tokenIndex = args.indexOf("--token");
const token = (tokenArg && tokenArg.slice("--token=".length))
  || (tokenIndex >= 0 && args[tokenIndex + 1])
  || args.find((arg) => !arg.startsWith("--"))
  || process.env.ESIOS_TOKEN
  || process.env.ESIOS_API_TOKEN;

if (!token || !token.trim()) {
  console.error("Falta el token de ESIOS. Pásalo al iniciar el servidor o configura ESIOS_TOKEN.");
  process.exit(1);
}

function sendFile(response, filePath) {
  fs.readFile(filePath, (error, data) => {
    if (error) {
      response.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      response.end("No encontrado");
      return;
    }
    const type = filePath.endsWith(".html") ? "text/html"
      : filePath.endsWith(".css") ? "text/css"
      : filePath.endsWith(".js") ? "text/javascript"
      : "application/octet-stream";
    response.writeHead(200, { "Content-Type": type });
    response.end(data);
  });
}

async function proxyEsios(request, response) {
  let body = "";
  request.on("data", (chunk) => {
    body += chunk;
    if (body.length > 10000) request.destroy();
  });
  request.on("end", async () => {
    try {
      const { startDate, endDate } = JSON.parse(body);
      if (!startDate || !endDate) throw new Error("Faltan las fechas del periodo.");

      const params = new URLSearchParams({
        start_date: `${startDate}T00:00:00+01:00`,
        end_date: `${endDate}T00:00:00+01:00`,
        time_trunc: "hour"
      });
      params.append("geo_ids[]", "8741");
      const result = await fetch(`https://api.esios.ree.es/indicators/1001?${params}`, {
        headers: { Accept: "application/json", "x-api-key": token.trim() }
      });
      const text = await result.text();
      response.writeHead(result.status, { "Content-Type": "application/json; charset=utf-8" });
      response.end(text);
    } catch (error) {
      response.writeHead(400, { "Content-Type": "application/json; charset=utf-8" });
      response.end(JSON.stringify({ error: `No se pudo consultar ESIOS: ${error.message}` }));
    }
  });
}

http.createServer((request, response) => {
  if (request.method === "POST" && request.url === "/api/esios") {
    proxyEsios(request, response);
    return;
  }
  if (request.method !== "GET") {
    response.writeHead(405);
    response.end();
    return;
  }
  const pathname = request.url === "/" ? "/index.html" : new URL(request.url, "http://localhost").pathname;
  const filePath = path.resolve(root, "." + pathname);
  if (!filePath.startsWith(root)) {
    response.writeHead(403);
    response.end();
    return;
  }
  sendFile(response, filePath);
}).listen(port, () => {
  console.log(`Web disponible en http://localhost:${port}`);
});
