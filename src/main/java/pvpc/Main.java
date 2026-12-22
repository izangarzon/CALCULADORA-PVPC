package pvpc;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/** Uso: [consumos.csv|xlsx] --token TOKEN [--contrato c.json] [--inicio AAAA-MM-DD] [--fin AAAA-MM-DD] [--salida f.csv] [--refrescar]
 *  Si no se pasa el CSV, el programa lo pide por consola. Si no se pasan fechas, se toman del propio CSV. */
public final class Main {
    private static final BufferedReader CONSOLA = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));

    public static void main(String[] args) {
        System.exit(ejecutar(args));
    }

    static int ejecutar(String[] a) {
        String envToken = System.getenv("ESIOS_TOKEN");
        if (envToken == null || envToken.isBlank()) {
            envToken = System.getenv("ESIOS_API_TOKEN");
        }
        String archivo = null, contrato = null, token = envToken, salida = "detalle_horario.csv";
        boolean manual = false, refrescar = false;
        LocalDate ini = null, fin = null;
        try {
            for (int i = 0; i < a.length; i++) {
                String arg = a[i];
                if ("--manual".equals(arg)) {
                    manual = true;
                } else if ("--refrescar".equals(arg)) {
                    refrescar = true;
                } else if (arg.startsWith("--inicio=")) {
                    ini = LocalDate.parse(arg.substring("--inicio=".length()));
                } else if ("--inicio".equals(arg)) {
                    ini = LocalDate.parse(valorArg(a, ++i, "--inicio"));
                } else if (arg.startsWith("--fin=")) {
                    fin = LocalDate.parse(arg.substring("--fin=".length()));
                } else if ("--fin".equals(arg)) {
                    fin = LocalDate.parse(valorArg(a, ++i, "--fin"));
                } else if (arg.startsWith("--contrato=")) {
                    contrato = arg.substring("--contrato=".length());
                } else if ("--contrato".equals(arg)) {
                    contrato = valorArg(a, ++i, "--contrato");
                } else if (arg.startsWith("--token=")) {
                    token = arg.substring("--token=".length());
                } else if ("--token".equals(arg)) {
                    token = valorArg(a, ++i, "--token");
                } else if (arg.startsWith("--salida=")) {
                    salida = arg.substring("--salida=".length());
                } else if ("--salida".equals(arg)) {
                    salida = valorArg(a, ++i, "--salida");
                } else if (arg.startsWith("--")) {
                    throw new DatosException(List.of("Opción desconocida: " + nombreOpcion(arg)));
                } else if (archivo == null && (arg.toLowerCase(Locale.ROOT).endsWith(".csv") || arg.toLowerCase(Locale.ROOT).endsWith(".xlsx") || Files.exists(Path.of(arg)))) {
                    archivo = arg;
                } else if (token == null || token.equals(envToken)) {
                    // Permite pasar el token como único argumento: run.cmd MI_TOKEN
                    token = arg;
                } else if (archivo == null) {
                    archivo = arg;
                } else {
                    throw new DatosException(List.of("Argumento no reconocido: " + arg));
                }
            }
            if (token == null || token.isBlank())
                throw new DatosException(List.of("Falta el token de ESIOS. Pásalo con --token TU_TOKEN (o variable ESIOS_TOKEN)."));

            if (!manual && (archivo == null || archivo.isBlank())) {
                listarConsumosDisponibles();
                System.out.println();
                System.out.println("Introduce la ruta del archivo CSV/XLSX de consumos y pulsa Enter.");
                System.out.println("Ejemplo: consumo-ejemplo-enero-2026.csv");
                archivo = pedir("Ruta del CSV: ");
            }
            if (!manual && (archivo == null || archivo.isBlank()))
                throw new DatosException(List.of("No se ha indicado ningún archivo CSV/XLSX."));

            Path rutaConsumos = manual ? null : resolverRuta(archivo);
            if (!manual && !Files.exists(rutaConsumos))
                throw new DatosException(List.of("No existe el archivo: " + rutaConsumos.toAbsolutePath()));
            if (!manual && Files.isDirectory(rutaConsumos))
                throw new DatosException(List.of("La ruta indicada es una carpeta, no un archivo CSV/XLSX: " + rutaConsumos.toAbsolutePath()));

            var lectura = manual
                    ? LectorConsumos.leerTexto(new String(System.in.readAllBytes(), StandardCharsets.UTF_8))
                    : LectorConsumos.leerArchivo(rutaConsumos);
            if (lectura.registros().isEmpty() && lectura.errores().isEmpty())
                throw new DatosException(List.of("No se encontró ningún registro de consumo en el archivo: " + rutaConsumos.getFileName()));
            if (!lectura.errores().isEmpty()) throw new DatosException(lectura.errores());

            System.out.println("Consumos leídos: " + lectura.registros().size() + " registros.");

            LocalDate minFecha = lectura.registros().stream().map(LectorConsumos.Registro::fecha).min(Comparator.naturalOrder()).orElseThrow();
            LocalDate maxFecha = lectura.registros().stream().map(LectorConsumos.Registro::fecha).max(Comparator.naturalOrder()).orElseThrow();
            if (ini == null) ini = minFecha;
            if (fin == null) fin = maxFecha;
            if (fin.isBefore(ini))
                throw new DatosException(List.of("La fecha fin (" + fin + ") es anterior a la fecha inicio (" + ini + ")"));

            var conv = LectorConsumos.aHorasUtc(lectura.registros());
            if (!conv.errores().isEmpty()) throw new DatosException(conv.errores());
            var errs = Calculo.validarPeriodo(conv.consumo(), ini, fin);
            if (!errs.isEmpty()) throw new DatosException(errs);

            if (token == null || token.isBlank()) throw new DatosException(List.of("Falta el token de ESIOS. Pásalo con --token TU_TOKEN (o variable ESIOS_TOKEN)."));

            Factura.Contrato contratoDatos = null;
            boolean contratoInteractivo = false;
            boolean contratoEjemplo = false;
            if (contrato != null) {
                contratoDatos = Factura.contratoDesdeJson(Files.readString(Path.of(contrato)));
            } else {
                Path defecto = Path.of("contrato_ejemplo.json");
                if (Files.isRegularFile(defecto)) {
                    System.out.println();
                    String respuesta = pedir("Se ha encontrado contrato_ejemplo.json. Pulsa Enter para usarlo, escribe N para introducir tus datos, o indica otro JSON: ", "S");
                    if (respuesta.equalsIgnoreCase("s") || respuesta.equalsIgnoreCase("si") || respuesta.equalsIgnoreCase("sí") || respuesta.isBlank()) {
                        contratoDatos = Factura.contratoDesdeJson(Files.readString(defecto));
                        contratoEjemplo = true;
                    } else if (respuesta.equalsIgnoreCase("n") || respuesta.equalsIgnoreCase("no")) {
                        contratoDatos = pedirContratoInteractivo();
                        contratoInteractivo = true;
                        guardarContratoSiQuiere(contratoDatos);
                    } else {
                        contratoDatos = Factura.contratoDesdeJson(Files.readString(Path.of(respuesta)));
                    }
                } else {
                    contratoDatos = pedirContratoInteractivo();
                    contratoInteractivo = true;
                    guardarContratoSiQuiere(contratoDatos);
                }
            }
            var precios = ClienteEsios.real(Path.of("cache_precios")).descargar(ini, fin, token, refrescar);
            var res = Calculo.calcular(conv.consumo(), precios, ini, fin);
            Factura.Resumen fac = null;
            if (contratoDatos != null)
                fac = Factura.calcular(res.totalCoste(), res.totalKwh(), contratoDatos, (int) (fin.toEpochDay() - ini.toEpochDay() + 1));
            guardarDetalle(res, Path.of(salida));
            System.out.println(informe(res, fac, ini, fin));
            System.out.println("\nDetalle horario guardado en " + salida);
            if (contratoEjemplo)
                System.out.println("AVISO: se ha usado contrato_ejemplo.json (valores ficticios). Pasa --contrato con tus datos reales para un total fiable.");
            if (contratoInteractivo)
                System.out.println("AVISO: revisa que los datos introducidos coinciden con tu contrato/factura.");
            return 0;
        } catch (DatosException e) {
            System.err.println("NO SE PUEDE CALCULAR. Problemas encontrados:");
            e.errores().stream().limit(50).forEach(m -> System.err.println("  - " + m));
            if (e.errores().size() > 50) System.err.println("  ... y " + (e.errores().size() - 50) + " más");
            return 1;
        } catch (DateTimeParseException e) {
            System.err.println("Error en fecha: " + e.getMessage());
            System.err.println("Formato esperado: AAAA-MM-DD (ejemplo: 2026-01-01).");
            return 1;
        } catch (ArrayIndexOutOfBoundsException e) {
            System.err.println("Error: faltan argumentos en el comando.");
            return 1;
        } catch (IOException e) {
            String msg = e.getMessage();
            if (msg == null || msg.isBlank()) msg = e.toString();
            System.err.println("Error al leer un archivo: " + msg);
            return 1;
        }
    }

    private static String valorArg(String[] args, int indice, String opcion) throws DatosException {
        if (indice >= args.length || args[indice].startsWith("--")) {
            throw new DatosException(List.of("La opción " + opcion + " necesita un valor"));
        }
        return args[indice];
    }

    private static String nombreOpcion(String arg) {
        int eq = arg.indexOf('=');
        return eq >= 0 ? arg.substring(0, eq) : arg;
    }

    private static Path resolverRuta(String valor) throws DatosException {
        String texto = valor == null ? "" : valor.trim();
        if ((texto.startsWith("\"") && texto.endsWith("\"")) || (texto.startsWith("'") && texto.endsWith("'"))) {
            texto = texto.substring(1, texto.length() - 1).trim();
        }
        if (texto.isEmpty()) {
            throw new DatosException(List.of("No se ha indicado ningún archivo CSV/XLSX."));
        }
        // Si el usuario pegó contenido CSV en vez de una ruta, damos una ayuda clara.
        if (!Files.exists(Path.of(texto)) && (texto.contains(";") || texto.contains(","))
                && (texto.contains("\n") || texto.toLowerCase(Locale.ROOT).contains("fecha"))) {
            throw new DatosException(List.of(
                    "Parece que has pegado el contenido del CSV en lugar de la ruta del archivo.",
                    "Guarda el CSV en la carpeta del proyecto y escribe su nombre, por ejemplo: consumo-ejemplo-enero-2026.csv"));
        }
        Path ruta = Path.of(texto);
        if (Files.exists(ruta)) return ruta;
        // Prueba en la carpeta actual por si se ejecutó desde otro sitio.
        Path porNombre = Path.of(".").resolve(texto).normalize();
        if (Files.exists(porNombre)) return porNombre;
        return ruta;
    }

    private static void listarConsumosDisponibles() {
        try {
            var archivos = new ArrayList<String>();
            try (var stream = Files.list(Path.of("."))) {
                stream.map(p -> p.getFileName().toString())
                        .filter(n -> {
                            String l = n.toLowerCase(Locale.ROOT);
                            boolean esConsumo = (l.endsWith(".csv") || l.endsWith(".xlsx"))
                                    && !l.startsWith("detalle_horario")
                                    && !l.startsWith("precios_");
                            return esConsumo;
                        })
                        .sorted()
                        .forEach(archivos::add);
            }
            if (!archivos.isEmpty()) {
                System.out.println("Archivos CSV/XLSX encontrados en la carpeta:");
                for (String n : archivos) System.out.println("  - " + n);
            }
        } catch (Exception ignored) {
            // Solo es una ayuda visual.
        }
    }

    private static Factura.Contrato pedirContratoInteractivo() throws IOException {
        System.out.println();
        System.out.println("Introduce los datos de tu contrato/factura (Enter acepta el valor por defecto cuando se indica).");
        System.out.println("Consejo: usa los valores de tu última factura para que el total sea realista.");
        BigDecimal potenciaPunta = pedirDecimal("Potencia punta P1 (kW)", null);
        BigDecimal potenciaValle = pedirDecimal("Potencia valle P2 (kW)", potenciaPunta);
        BigDecimal precioPunta = pedirDecimal("Precio potencia punta (€/kW·día)", null);
        BigDecimal precioValle = pedirDecimal("Precio potencia valle (€/kW·día)", precioPunta);
        BigDecimal bonoSocial = pedirDecimal("Bono social / financiación bono social (€/día)", BigDecimal.ZERO);
        BigDecimal ieePct = pedirDecimal("Impuesto eléctrico (%)", new BigDecimal("5.11269632"));
        BigDecimal ieeMin = pedirDecimal("Mínimo impuesto eléctrico (€/MWh)", new BigDecimal("0.5"));
        BigDecimal alquiler = pedirDecimal("Alquiler contador (€/mes)", new BigDecimal("0.81"));
        BigDecimal iva = pedirDecimal("IVA (%)", new BigDecimal("21"));
        return new Factura.Contrato(potenciaPunta, potenciaValle, precioPunta, precioValle, bonoSocial, ieePct, ieeMin, alquiler, iva);
    }

    private static void guardarContratoSiQuiere(Factura.Contrato c) throws IOException {
        String respuesta = pedir("¿Guardar estos datos en mi_contrato.json para no repetirlos? (s/N): ", "N");
        if (respuesta.equalsIgnoreCase("s") || respuesta.equalsIgnoreCase("si") || respuesta.equalsIgnoreCase("sí")) {
            Path ruta = Path.of("mi_contrato.json");
            Files.writeString(ruta, contratoAJson(c), StandardCharsets.UTF_8);
            System.out.println("Contrato guardado en " + ruta.toAbsolutePath());
        }
    }

    private static String contratoAJson(Factura.Contrato c) {
        String nl = System.lineSeparator();
        return "{" + nl
                + "  \"potencia_punta_kw\": " + c.potenciaPuntaKw().toPlainString() + "," + nl
                + "  \"potencia_valle_kw\": " + c.potenciaValleKw().toPlainString() + "," + nl
                + "  \"precio_potencia_punta_eur_kw_dia\": " + c.precioPotenciaPuntaEurKwDia().toPlainString() + "," + nl
                + "  \"precio_potencia_valle_eur_kw_dia\": " + c.precioPotenciaValleEurKwDia().toPlainString() + "," + nl
                + "  \"bono_social_eur_dia\": " + c.bonoSocialEurDia().toPlainString() + "," + nl
                + "  \"impuesto_electrico_pct\": " + c.impuestoElectricoPct().toPlainString() + "," + nl
                + "  \"impuesto_electrico_minimo_eur_mwh\": " + c.impuestoElectricoMinimoEurMwh().toPlainString() + "," + nl
                + "  \"alquiler_contador_eur_mes\": " + c.alquilerContadorEurMes().toPlainString() + "," + nl
                + "  \"iva_pct\": " + c.ivaPct().toPlainString() + nl
                + "}" + nl;
    }
    private static String pedir(String mensaje) throws IOException {
        System.out.print(mensaje);
        System.out.flush();
        String linea = CONSOLA.readLine();
        if (linea == null) return null;
        linea = linea.trim();
        if (linea.length() >= 2 && linea.startsWith("\"") && linea.endsWith("\"")) {
            linea = linea.substring(1, linea.length() - 1).trim();
        }
        return linea;
    }

    private static String pedir(String mensaje, String defecto) throws IOException {
        String valor = pedir(mensaje);
        if (valor == null || valor.isBlank()) return defecto;
        return valor;
    }

    private static BigDecimal pedirDecimal(String mensaje, BigDecimal defecto) throws IOException {
        while (true) {
            String textoDefecto = defecto == null ? "" : defecto.toPlainString();
            String etiqueta = defecto == null ? mensaje : mensaje + " [" + textoDefecto + "]: ";
            String valor = pedir(defecto == null ? mensaje : etiqueta);
            if ((valor == null || valor.isBlank()) && defecto != null) return defecto;
            if (valor == null || valor.isBlank()) {
                System.out.println("  Valor obligatorio.");
                continue;
            }
            valor = valor.trim().replace(',', '.');
            try {
                return new BigDecimal(valor);
            } catch (NumberFormatException e) {
                System.out.println("  Número no válido: " + valor);
            }
        }
    }

    static void guardarDetalle(Calculo.Resultado r, Path f) throws IOException {
        StringBuilder b = new StringBuilder("fecha_hora_local;utc;kwh;precio_eur_kwh;coste_eur\n");
        for (var l : r.lineas())
            b.append(l.local()).append(';').append(l.utc()).append(';').append(l.kwh().toPlainString()).append(';')
                    .append(l.precio().toPlainString()).append(';').append(l.coste().toPlainString()).append('\n');
        Files.writeString(f, b.toString());
    }

    private static String f(BigDecimal x, int n) {
        return x.setScale(n, RoundingMode.HALF_UP).toPlainString();
    }

    static String informe(Calculo.Resultado r, Factura.Resumen fac, LocalDate ini, LocalDate fin) {
        StringBuilder b = new StringBuilder();
        b.append("========================================\n");
        b.append("RESULTADO PVPC\n");
        b.append("========================================\n");
        b.append("Periodo analizado: ").append(ini).append(" a ").append(fin).append("  (").append(r.lineas().size()).append(" horas)\n");
        b.append("Consumo total:     ").append(f(r.totalKwh(), 3)).append(" kWh\n");
        b.append("Coste energía:     ").append(f(r.totalCoste(), 4)).append(" € (PVPC hora a hora)\n");
        b.append("Precio medio:      ").append(r.precioMedio() == null ? "—" : f(r.precioMedio(), 5)).append(" €/kWh\n");
        b.append("Precio mín.:       ").append(f(r.precioMin().precio(), 5)).append(" €/kWh (").append(r.precioMin().local()).append(")\n");
        b.append("Precio máx.:       ").append(f(r.precioMax().precio(), 5)).append(" €/kWh (").append(r.precioMax().local()).append(")\n");
        b.append("Día más caro:      ").append(r.diaMayor().getKey()).append(" (").append(f(r.diaMayor().getValue().coste(), 4)).append(" €)\n");
        b.append("Día más barato:    ").append(r.diaMenor().getKey()).append(" (").append(f(r.diaMenor().getValue().coste(), 4)).append(" €)\n");

        if (fac != null) {
            b.append("\nFACTURA ESTIMADA\n");
            b.append(String.format("  %-24s %10s €%n", "Energía (PVPC)", fac.energia()));
            b.append(String.format("  %-24s %10s €%n", "Potencia", fac.potencia()));
            b.append(String.format("  %-24s %10s €%n", "Bono social", fac.bonoSocial()));
            b.append(String.format("  %-24s %10s €%n", "Impuesto eléctrico", fac.impuestoElectrico()));
            b.append(String.format("  %-24s %10s €%n", "Alquiler contador", fac.alquilerContador()));
            b.append(String.format("  %-24s %10s €%n", "Base IVA", fac.baseIva()));
            b.append(String.format("  %-24s %10s €%n", "IVA", fac.iva()));
            b.append("----------------------------------------\n");
            b.append(String.format("  %-24s %10s €%n", "TOTAL ESTIMADO", fac.total()));
        }

        b.append("\nDesglose por día (kWh, €):\n");
        r.porDia().forEach((d, a) -> b.append(String.format("  %s %10s %10s%n", d, f(a.kwh(), 3), f(a.coste(), 4))));
        b.append("\nDesglose por hora del día (acumulado mes, kWh, €):\n");
        r.porHoraDelDia().forEach((h, a) -> b.append(String.format("  %02d:00 %10s %10s%n", h, f(a.kwh(), 3), f(a.coste(), 4))));
        return b.toString();
    }
}
