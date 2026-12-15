package pvpc;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cliente de la API oficial de ESIOS para el indicador 1001 (FEU PVPC 2.0TD),
 * zona 8741 (Península).
 *
 * <p>
 * La API devuelve €/MWh; aquí se convierte a €/kWh dividiendo entre 1000. La
 * autenticación se envía en cabeceras y el token nunca se escribe en consola ni
 * en la caché.
 * </p>
 */
public final class ClienteEsios {

    @FunctionalInterface
    public interface Peticion {
        String get(String url, Map<String, String> headers) throws IOException, InterruptedException;
    }

    private static final String BASE = "https://api.esios.ree.es";
    private static final String INDICADOR = "1001";
    private static final int GEO_PENINSULA = 8741;
    private static final DateTimeFormatter FECHA_API =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
    private static final Pattern OBJETO = Pattern.compile("\\{[^{}]*\\}");

    private final Peticion peticion;
    private final Path cacheDir;

    public ClienteEsios(Peticion peticion, Path cacheDir) {
        this.peticion = peticion;
        this.cacheDir = cacheDir;
    }

    /**
     * Cliente real con HttpClient. La caché es opcional (null la desactiva).
     */
    public static ClienteEsios real(Path cacheDir) {
        return new ClienteEsios(ClienteEsios::httpGet, cacheDir);
    }

    public Map<Instant, BigDecimal> descargar(LocalDate inicio, LocalDate fin, String token)
            throws DatosException {
        return descargar(inicio, fin, token, false);
    }

    public Map<Instant, BigDecimal> descargar(LocalDate inicio, LocalDate fin, String token, boolean refrescar)
            throws DatosException {
        List<Instant> esperadas = Tiempo.horasPeriodo(inicio, fin);
        if (!refrescar && cacheDir != null) {
            Map<Instant, BigDecimal> cache = leerCache(inicio, fin, esperadas);
            if (!cache.isEmpty()) {
                return cache;
            }
        }
        if (token == null || token.isBlank()) {
            throw new DatosException("Falta el token de ESIOS. Pásalo con --token TU_TOKEN (o variable ESIOS_TOKEN)");
        }

        String url = construirUrl(inicio, fin);
        Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "application/json; application/vnd.esios-api-v1+json");
        headers.put("x-api-key", token);
        headers.put("Authorization", "Token token=" + token);

        String json;
        try {
            json = peticion.get(url, headers);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatosException("Consulta a ESIOS interrumpida");
        } catch (IOException e) {
            throw new DatosException("No se pudo consultar ESIOS: " + e.getMessage());
        }
        if (json == null || json.isBlank()) {
            throw new DatosException("ESIOS devolvió una respuesta vacía");
        }

        Map<Instant, BigDecimal> precios = parsear(json);
        Set<Instant> esperado = new HashSet<>(esperadas);
        precios.entrySet().removeIf(e -> !esperado.contains(e.getKey()));

        if (cacheDir != null && precios.keySet().containsAll(esperadas)) {
            guardarCache(inicio, fin, esperadas, precios);
        }
        return precios;
    }

    private static String construirUrl(LocalDate inicio, LocalDate fin) {
        String desde = inicio.atStartOfDay(Tiempo.ZONA).toOffsetDateTime().format(FECHA_API);
        String hasta = fin.atTime(23, 59, 59).atZone(Tiempo.ZONA).toOffsetDateTime().format(FECHA_API);
        return BASE + "/indicators/" + INDICADOR
                + "?geo_ids%5B%5D=" + GEO_PENINSULA
                + "&time_trunc=hour"
                + "&start_date=" + codificar(desde)
                + "&end_date=" + codificar(hasta);
    }

    private static String codificar(String valor) {
        return URLEncoder.encode(valor, StandardCharsets.UTF_8);
    }

    private static Map<Instant, BigDecimal> parsear(String json) {
        Map<Instant, BigDecimal> precios = new LinkedHashMap<>();
        String bloque = extraerArrayValores(json);
        if (bloque == null) {
            return precios;
        }
        Matcher matcher = OBJETO.matcher(bloque);
        while (matcher.find()) {
            String objeto = matcher.group();
            String fecha = extraerCadena(objeto, "datetime_utc");
            if (fecha == null) {
                fecha = extraerCadena(objeto, "datetime");
            }
            String valor = extraerNumero(objeto, "value");
            String geo = extraerNumero(objeto, "geo_id");
            if (fecha == null || valor == null || geo == null) {
                continue;
            }
            int geoId;
            try {
                geoId = Integer.parseInt(geo);
            } catch (NumberFormatException e) {
                continue;
            }
            if (geoId != GEO_PENINSULA) {
                continue;
            }
            Instant instant = parsearInstante(fecha);
            if (instant == null) {
                continue;
            }
            try {
                BigDecimal eurKwh = new BigDecimal(valor).movePointLeft(3);
                precios.put(instant, eurKwh);
            } catch (NumberFormatException ignored) {
                // Un valor no numérico no se inventa: quedará como hora ausente.
            }
        }
        return precios;
    }

    private static String extraerArrayValores(String json) {
        int clave = json.indexOf("\"values\"");
        if (clave < 0) {
            return null;
        }
        int inicio = json.indexOf('[', clave);
        if (inicio < 0) {
            return null;
        }
        int profundidad = 0;
        boolean cadena = false;
        boolean escape = false;
        for (int i = inicio; i < json.length(); i++) {
            char c = json.charAt(i);
            if (cadena) {
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    cadena = false;
                }
            } else if (c == '"') {
                cadena = true;
            } else if (c == '[') {
                profundidad++;
            } else if (c == ']') {
                profundidad--;
                if (profundidad == 0) {
                    return json.substring(inicio + 1, i);
                }
            }
        }
        return null;
    }

    private static String extraerCadena(String objeto, String clave) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(clave) + "\"\\s*:\\s*\"([^\"]*)\"")
                .matcher(objeto);
        return m.find() ? m.group(1) : null;
    }

    private static String extraerNumero(String objeto, String clave) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(clave)
                + "\"\\s*:\\s*\"?(-?\\d+(?:[.,]\\d+)?(?:[eE][+-]?\\d+)?)\"?").matcher(objeto);
        return m.find() ? m.group(1).replace(',', '.') : null;
    }

    private static Instant parsearInstante(String texto) {
        String valor = texto.trim();
        try {
            if (valor.endsWith("Z") || valor.contains("+") || valor.lastIndexOf('-') > 9) {
                return OffsetDateTime.parse(valor).toInstant();
            }
        } catch (Exception ignored) {
            // Se intenta como hora local.
        }
        try {
            return Instant.parse(valor);
        } catch (Exception ignored) {
            // Se intenta como hora local de Madrid.
        }
        try {
            return LocalDateTime.parse(valor).atZone(Tiempo.ZONA).toInstant();
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<Instant, BigDecimal> leerCache(LocalDate inicio, LocalDate fin, List<Instant> esperadas) {
        Path archivo = archivoCache(inicio, fin);
        if (!Files.isRegularFile(archivo)) {
            return Map.of();
        }
        try {
            Map<Instant, BigDecimal> precios = new LinkedHashMap<>();
            List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
            for (String linea : lineas) {
                if (linea.isBlank() || linea.startsWith("instant")) {
                    continue;
                }
                String[] partes = linea.split(";", 2);
                if (partes.length == 2) {
                    precios.put(Instant.parse(partes[0]), new BigDecimal(partes[1]));
                }
            }
            return precios.keySet().containsAll(esperadas) ? precios : Map.of();
        } catch (Exception e) {
            return Map.of();
        }
    }

    private void guardarCache(LocalDate inicio, LocalDate fin, List<Instant> esperadas,
            Map<Instant, BigDecimal> precios) {
        try {
            Files.createDirectories(cacheDir);
            StringBuilder texto = new StringBuilder("instant;precio_eur_kwh\n");
            for (Instant hora : esperadas) {
                texto.append(hora).append(';').append(precios.get(hora).toPlainString()).append('\n');
            }
            Files.writeString(archivoCache(inicio, fin), texto.toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // La caché es una optimización: si falla, el cálculo sigue siendo válido.
        }
    }

    private Path archivoCache(LocalDate inicio, LocalDate fin) {
        return cacheDir.resolve("precios_" + INDICADOR + "_" + GEO_PENINSULA + "_"
                + inicio + "_" + fin + ".csv");
    }

    private static String httpGet(String url, Map<String, String> headers)
            throws IOException, InterruptedException {
        HttpClient cliente = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        IOException ultimo = null;
        for (int intento = 1; intento <= 3; intento++) {
            try {
                HttpRequest.Builder peticion = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(30))
                        .GET();
                headers.forEach(peticion::header);
                HttpResponse<String> respuesta = cliente.send(peticion.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int codigo = respuesta.statusCode();
                if (codigo == 200) {
                    return respuesta.body();
                }
                if (codigo == 401 || codigo == 403) {
                    throw new IOException("ESIOS rechazó el token (HTTP " + codigo
                            + "). Comprueba ESIOS_TOKEN/ESIOS_API_TOKEN");
                }
                if ((codigo == 429 || codigo >= 500) && intento < 3) {
                    Thread.sleep(500L * intento);
                    continue;
                }
                throw new IOException("ESIOS devolvió HTTP " + codigo);
            } catch (IOException e) {
                ultimo = e;
                if (intento < 3 && !e.getMessage().contains("token")) {
                    try {
                        Thread.sleep(500L * intento);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw interrupted;
                    }
                } else {
                    throw e;
                }
            }
        }
        throw ultimo == null ? new IOException("Error desconocido al consultar ESIOS") : ultimo;
    }
}
