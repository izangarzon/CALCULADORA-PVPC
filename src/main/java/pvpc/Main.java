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
                System.out.println("Token de ESIOS cargado.");
                System.out.println("Introduce la ruta del CSV/XLSX de consumos y pulsa Enter.");
                System.out.println("Ejemplo: consumo-ejemplo-enero-2026.csv");
                archivo = pedir("Ruta del CSV: ");
            }
            if (!manual && (archivo == null || archivo.isBlank()))
                throw new DatosException(List.of("No se ha indicado el archivo de consumos"));

            var lectura = manual
                    ? LectorConsumos.leerTexto(new String(System.in.readAllBytes(), StandardCharsets.UTF_8))
                    : LectorConsumos.leerArchivo(Path.of(archivo));
            if (lectura.registros().isEmpty() && lectura.errores().isEmpty())
                throw new DatosException(List.of("No se encontró ningún registro en el archivo"));
            if (!lectura.errores().isEmpty()) throw new DatosException(lectura.errores());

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
                    } else {
                        contratoDatos = Factura.contratoDesdeJson(Files.readString(Path.of(respuesta)));
                    }
                } else {
                    contratoDatos = pedirContratoInteractivo();
                    contratoInteractivo = true;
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
        } catch (IOException | DateTimeParseException | ArrayIndexOutOfBoundsException e) {
            System.err.println("Error: " + e.getMessage());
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

    private static void listarConsumosDisponibles() {
        try {
            var archivos = new ArrayList<String>();
            try (var stream = Files.list(Path.of("."))) {
                stream.map(p -> p.getFileName().toString())
                        .filter(n -> {
                            String l = n.toLowerCase(Locale.ROOT);
                            return l.endsWith(".csv") || l.endsWith(".xlsx");
                        })
                        .sorted()
                        .forEach(archivos::add);
            }
            if (!archivos.isEmpty()) {
                System.out.println("Archivos CSV/XLSX encontrados:");
                for (String n : archivos) System.out.println("  - " + n);
            }
        } catch (Exception ignored) {
            // Solo es una ayuda visual.
        }
    }

    private static Factura.Contrato pedirContratoInteractivo() throws IOException {
        System.out.println();
        System.out.println("No se ha indicado contrato. Introduce los datos de tu contrato (pulsa Enter para usar el valor por defecto cuando se muestre).");
        BigDecimal potenciaPunta = pedirDecimal("Potencia punta P1 (kW): ", null);
        BigDecimal potenciaValle = pedirDecimal("Potencia valle P2 (kW) [" + potenciaPunta.toPlainString() + "]: ", potenciaPunta);
        BigDecimal precioPunta = pedirDecimal("Precio potencia punta (€/kW·día): ", null);
        BigDecimal precioValle = pedirDecimal("Precio potencia valle (€/kW·día) [" + precioPunta.toPlainString() + "]: ", precioPunta);
        BigDecimal bonoSocial = pedirDecimal("Bono social / financiación (€/día) [0]: ", BigDecimal.ZERO);
        BigDecimal ieePct = pedirDecimal("Impuesto eléctrico (%) [5.11269632]: ", new BigDecimal("5.11269632"));
        BigDecimal ieeMin = pedirDecimal("Mínimo impuesto eléctrico (€/MWh) [0.5]: ", new BigDecimal("0.5"));
        BigDecimal alquiler = pedirDecimal("Alquiler contador (€/mes) [0.81]: ", new BigDecimal("0.81"));
        BigDecimal iva = pedirDecimal("IVA (%) [21]: ", new BigDecimal("21"));
        return new Factura.Contrato(potenciaPunta, potenciaValle, precioPunta, precioValle, bonoSocial, ieePct, ieeMin, alquiler, iva);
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
        b.append("PERIODO ").append(ini).append(" a ").append(fin).append("  (").append(r.lineas().size()).append(" horas)\n");
        b.append("Consumo total: ").append(f(r.totalKwh(), 3)).append(" kWh\n");
        b.append("Coste energía: ").append(f(r.totalCoste(), 4)).append(" €\n");
        b.append("Precio medio ponderado: ").append(r.precioMedio() == null ? "—" : f(r.precioMedio(), 5)).append(" €/kWh\n");
        b.append("Precio PVPC mín: ").append(f(r.precioMin().precio(), 5)).append(" €/kWh (").append(r.precioMin().local()).append(")\n");
        b.append("Precio PVPC máx: ").append(f(r.precioMax().precio(), 5)).append(" €/kWh (").append(r.precioMax().local()).append(")\n");
        b.append("Día de mayor coste: ").append(r.diaMayor().getKey()).append(" (").append(f(r.diaMayor().getValue().coste(), 4)).append(" €)\n");
        b.append("Día de menor coste: ").append(r.diaMenor().getKey()).append(" (").append(f(r.diaMenor().getValue().coste(), 4)).append(" €)\n");
        b.append("\nDesglose por día (kWh, €):\n");
        r.porDia().forEach((d, a) -> b.append(String.format("  %s %10s %10s%n", d, f(a.kwh(), 3), f(a.coste(), 4))));
        b.append("\nDesglose por hora del día, acumulado (kWh, €):\n");
        r.porHoraDelDia().forEach((h, a) -> b.append(String.format("  %02d:00 %10s %10s%n", h, f(a.kwh(), 3), f(a.coste(), 4))));
        if (fac != null) {
            b.append("\nFACTURA\n");
            b.append(String.format("  %-20s%10s €%n  %-20s%10s €%n  %-20s%10s €%n  %-20s%10s €%n  %-20s%10s €%n  %-20s%10s €%n  %-20s%10s €%n  %-20s%10s €%n",
                    "energía", fac.energia(), "potencia", fac.potencia(), "bono social", fac.bonoSocial(),
                    "impuesto eléctrico", fac.impuestoElectrico(), "alquiler contador", fac.alquilerContador(),
                    "base IVA", fac.baseIva(), "IVA", fac.iva(), "TOTAL", fac.total()));
        }
        return b.toString();
    }
}
