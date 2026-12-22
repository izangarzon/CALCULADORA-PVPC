package pvpc;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Pruebas sin dependencias: ejecuta este main (flecha verde en IntelliJ). Sale con código 1 si algo falla. */
public class PruebasNucleo {
    static int fallos = 0, total = 0;

    interface Prueba { void run() throws Exception; }

    static void test(String nombre, Prueba p) {
        total++;
        try {
            p.run();
            System.out.println("OK    " + nombre);
        } catch (Throwable t) {
            fallos++;
            System.out.println("FALLO " + nombre + " -> " + t);
        }
    }

    static void igual(Object esperado, Object real) {
        if (!Objects.equals(esperado, real)) throw new AssertionError("esperado <" + esperado + "> pero fue <" + real + ">");
    }

    static void igualNum(String esperado, BigDecimal real) {
        if (new BigDecimal(esperado).compareTo(real) != 0) throw new AssertionError("esperado " + esperado + " pero fue " + real);
    }

    static BigDecimal bd(String s) { return new BigDecimal(s); }

    static String apiJson(Map<Instant, Integer> mwh) {
        StringBuilder b = new StringBuilder("{\"indicator\":{\"id\":1001,\"values\":[");
        boolean primero = true;
        for (var e : mwh.entrySet()) {
            for (int[] zona : new int[][]{{8741, e.getValue()}, {8742, 9999}}) { // 8742 = otra zona: debe ignorarse
                if (!primero) b.append(',');
                primero = false;
                b.append("{\"value\":").append(zona[1]).append(",\"datetime_utc\":\"").append(e.getKey()).append("\",\"geo_id\":").append(zona[0]).append('}');
            }
        }
        return b.append("]}}").toString().replace("T00:00:00Z", "T00:00:00.000Z");
    }

    static Map<Instant, BigDecimal> precios(Map<Instant, Integer> mwh, LocalDate i, LocalDate f) throws DatosException {
        return new ClienteEsios((u, h) -> apiJson(mwh), null).descargar(i, f, "TOKEN");
    }

    static Map<Instant, BigDecimal> consumo(String csv) {
        var l = LectorConsumos.leerTexto(csv);
        var c = LectorConsumos.aHorasUtc(l.registros());
        if (!l.errores().isEmpty() || !c.errores().isEmpty()) throw new AssertionError(l.errores() + "" + c.errores());
        return c.consumo();
    }

    public static void main(String[] args) {
        LocalDate nov1 = LocalDate.of(2026, 11, 1), nov30 = LocalDate.of(2026, 11, 30);

        test("lectura: formatos y coma decimal", () -> {
            var l = LectorConsumos.leerTexto("Fecha;Hora;Consumo (kWh)\n01/11/2026;00:00;0,35\n2026-11-01;1;1.234,5\n");
            igual(List.of(), l.errores());
            igualNum("0.35", l.registros().get(0).kwh());
            igualNum("1234.5", l.registros().get(1).kwh());
            igual(1, l.registros().get(1).hora());
        });

        test("lectura: ignora preámbulo y reconoce archivo vacío", () -> {
            var l = LectorConsumos.leerTexto("Informe de consumos\n\nFecha;Hora;kWh\n01/11/2026;00:00;0,35\n");
            igual(List.of(), l.errores());
            igual(1, l.registros().size());
            igual(List.of("El archivo está vacío"), LectorConsumos.leerTexto(" \n").errores());
        });

        test("lectura: errores localizados por fila", () -> {
            // 00:30 se acepta como cuarto de hora (mejora real de formatos de distribuidora).
            var l = LectorConsumos.leerTexto("Fecha;Hora;kWh\n31/02/2026;00:00;1\n01/11/2026;00:00;abc\n01/11/2026;24:00;1\n01/11/2026;00:30;1\n");
            igual(3, l.errores().size());
            if (!l.errores().get(0).startsWith("Fila 2")) throw new AssertionError(l.errores().get(0));
            // Debe haber aceptado el cuarto de hora.
            igual(1, l.registros().size());
            igual(0, l.registros().get(0).hora());
        });

        test("lectura: duplicados", () -> {
            var c = LectorConsumos.aHorasUtc(LectorConsumos.leerTexto("01/11/2026;5;1\n01/11/2026;5;2\n").registros());
            igual(1, c.errores().size());
            if (!c.errores().get(0).contains("duplicado") || !c.errores().get(0).contains("01/11/2026 05:00")) throw new AssertionError(c.errores().get(0));
        });

        test("lectura: cuartos de hora se agregan a la hora", () -> {
            var l = LectorConsumos.leerTexto("fecha_hora,consumo_kwh\n2026-01-01T00:00:00+01:00,0.10\n2026-01-01T00:15:00+01:00,0.20\n2026-01-01T00:30:00+01:00,0.30\n2026-01-01T00:45:00+01:00,0.40\n");
            igual(0, l.errores().size());
            igual(1, l.registros().size());
            igual(0, l.registros().get(0).hora());
            igualNum("1.00", l.registros().get(0).kwh());
        });

        test("cálculo: ejemplo del enunciado a mano (0,1326 €)", () -> {
            Map<Integer, String[]> filas = Map.of(0, new String[]{"0,35", "120"}, 1, new String[]{"0,28", "100"},
                    2, new String[]{"0,42", "90"}, 3, new String[]{"0,31", "80"});
            StringBuilder csv = new StringBuilder();
            for (int h = 0; h < 24; h++) csv.append("01/11/2026;").append(h).append(';').append(filas.containsKey(h) ? filas.get(h)[0] : "0").append('\n');
            var horas = Tiempo.horasPeriodo(nov1, nov1);
            Map<Instant, Integer> mwh = new LinkedHashMap<>();
            for (int i = 0; i < horas.size(); i++) mwh.put(horas.get(i), filas.containsKey(i) ? Integer.parseInt(filas.get(i)[1]) : 100);
            var r = Calculo.calcular(consumo(csv.toString()), precios(mwh, nov1, nov1), nov1, nov1);
            igualNum("0.1326", r.totalCoste());
            igualNum("1.36", r.totalKwh());
            igualNum("0.08", r.precioMin().precio());
        });

        test("cálculo: mes completo = cálculo independiente y no usa precio medio", () -> {
            var horas = Tiempo.horasPeriodo(nov1, nov30);
            igual(720, horas.size());
            Map<Instant, BigDecimal> cons = new HashMap<>();
            Map<Instant, Integer> mwh = new LinkedHashMap<>();
            BigDecimal esperado = BigDecimal.ZERO, sumaPrecios = BigDecimal.ZERO;
            for (int i = 0; i < horas.size(); i++) {
                BigDecimal k = BigDecimal.valueOf(i % 7 + 1).movePointLeft(1);
                int p = 50 + (i * 37) % 130;
                cons.put(horas.get(i), k);
                mwh.put(horas.get(i), p);
                esperado = esperado.add(k.multiply(BigDecimal.valueOf(p)).movePointLeft(3));
                sumaPrecios = sumaPrecios.add(BigDecimal.valueOf(p));
            }
            var r = Calculo.calcular(cons, precios(mwh, nov1, nov30), nov1, nov30);
            igualNum(esperado.toPlainString(), r.totalCoste());
            BigDecimal conMedia = r.totalKwh().multiply(sumaPrecios.divide(BigDecimal.valueOf(720), 20, java.math.RoundingMode.HALF_UP)).movePointLeft(3);
            if (conMedia.compareTo(r.totalCoste()) == 0) throw new AssertionError("coincide con el cálculo por precio medio");
            igual(30, r.porDia().size());
            igualNum(esperado.toPlainString(), r.porDia().values().stream().map(Calculo.Acum::coste).reduce(BigDecimal.ZERO, BigDecimal::add));
        });

        test("falta un precio: se identifica la hora y no hay resultado", () -> {
            var horas = Tiempo.horasPeriodo(nov1, nov1);
            Map<Instant, BigDecimal> cons = new HashMap<>();
            Map<Instant, Integer> mwh = new LinkedHashMap<>();
            for (int i = 0; i < horas.size(); i++) { cons.put(horas.get(i), BigDecimal.ONE); if (i != 7) mwh.put(horas.get(i), 100); }
            try {
                Calculo.calcular(cons, precios(mwh, nov1, nov1), nov1, nov1);
                throw new AssertionError("debería haber fallado");
            } catch (DatosException e) {
                igual(List.of("01/11/2026 07:00 CET: falta el precio PVPC de esta hora"), e.errores());
            }
        });

        test("falta consumo y consumo fuera de periodo", () -> {
            var horas = Tiempo.horasPeriodo(nov1, nov1);
            Map<Instant, BigDecimal> cons = new HashMap<>();
            for (int i = 0; i < horas.size(); i++) if (i != 3) cons.put(horas.get(i), BigDecimal.ONE);
            cons.put(Tiempo.horasPeriodo(nov1.plusDays(1), nov1.plusDays(1)).get(0), BigDecimal.ONE);
            var errs = Calculo.validarPeriodo(cons, nov1, nov1);
            igual(2, errs.size());
            if (!errs.stream().anyMatch(e -> e.contains("03:00") && e.contains("falta"))) throw new AssertionError(errs.toString());
            if (!errs.stream().anyMatch(e -> e.contains("02/11/2026 00:00") && e.contains("fuera"))) throw new AssertionError(errs.toString());
        });

        test("cambio de hora de octubre: 25 horas", () -> {
            LocalDate d = LocalDate.of(2026, 10, 25);
            igual(25, Tiempo.horasPeriodo(d, d).size());
            StringBuilder csv = new StringBuilder();
            for (int h : new int[]{0, 1, 2, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23}) csv.append("25/10/2026;").append(h).append(";1\n");
            var c = consumo(csv.toString());
            igual(25, c.size());
            igual(List.of(), Calculo.validarPeriodo(c, d, d));
            var dos = c.keySet().stream().map(Tiempo::etiqueta).filter(s -> s.contains("02:00")).sorted().toList();
            igual(List.of("25/10/2026 02:00 CEST", "25/10/2026 02:00 CET"), dos);
        });

        test("octubre con solo 24 horas: avisa de la que falta", () -> {
            LocalDate d = LocalDate.of(2026, 10, 25);
            StringBuilder csv = new StringBuilder();
            for (int h = 0; h < 24; h++) csv.append("25/10/2026;").append(h).append(";1\n");
            var errs = Calculo.validarPeriodo(consumo(csv.toString()), d, d);
            igual(1, errs.size());
            if (!errs.get(0).contains("02:00 CET")) throw new AssertionError(errs.get(0));
        });

        test("cambio de hora de marzo: 23 horas y hora inexistente", () -> {
            LocalDate d = LocalDate.of(2026, 3, 29);
            igual(23, Tiempo.horasPeriodo(d, d).size());
            var c = LectorConsumos.aHorasUtc(LectorConsumos.leerTexto("29/03/2026;2;1").registros());
            if (!c.errores().get(0).contains("inexistente")) throw new AssertionError(c.errores().get(0));
        });

        test("ESIOS: petición, unidades (€/MWh -> €/kWh) y zona", () -> {
            String[] visto = new String[2];
            var cli = new ClienteEsios((u, h) -> {
                visto[0] = u;
                visto[1] = h.get("x-api-key");
                return apiJson(Map.of(Instant.parse("2026-11-01T00:00:00Z"), 120));
            }, null);
            var p = cli.descargar(nov1, nov1, "ABC");
            for (String t : new String[]{"/indicators/1001?", "geo_ids%5B%5D=8741", "time_trunc=hour", "start_date=2026-11-01T00%3A00%3A00%2B01%3A00"})
                if (!visto[0].contains(t)) throw new AssertionError("falta " + t + " en " + visto[0]);
            igual("ABC", visto[1]);
            igual(1, p.size());
            igualNum("0.12", p.get(Instant.parse("2026-11-01T00:00:00Z")));
        });

        test("factura a mano (145,16 €)", () -> {
            var k = Factura.contratoDesdeJson("""
                {"potencia_punta_kw":4,"potencia_valle_kw":4,"precio_potencia_punta_eur_kw_dia":0.1,
                 "precio_potencia_valle_eur_kw_dia":0.01,"bono_social_eur_dia":0.01,"impuesto_electrico_pct":5,
                 "impuesto_electrico_minimo_eur_mwh":0.5,"alquiler_contador_eur_mes":0.8,"iva_pct":21}""");
            var f = Factura.calcular(bd("100"), bd("500"), k, 30);
            igualNum("13.20", f.potencia());
            igualNum("0.30", f.bonoSocial());
            igualNum("5.68", f.impuestoElectrico());   // 113,50 × 5 % = 5,675
            igualNum("0.79", f.alquilerContador());    // 0,8 × 12 / 365 × 30
            igualNum("25.19", f.iva());                // 119,97 × 21 %
            igualNum("145.16", f.total());
        });

        test("contrato: faltan campos obligatorios", () -> {
            try { Factura.contratoDesdeJson("{\"iva_pct\":21}"); throw new AssertionError("debería fallar"); }
            catch (DatosException e) { igual(7, e.errores().size()); }
        });

        test("Excel .xlsx (fecha y hora numéricas, hora como texto)", () -> {
            Path f = Files.createTempFile("consumos", ".xlsx");
            long serial = LocalDate.of(2026, 11, 1).toEpochDay() - LocalDate.of(1899, 12, 30).toEpochDay();
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(f))) {
                z.putNextEntry(new ZipEntry("xl/sharedStrings.xml"));
                z.write("<sst><si><t>Fecha</t></si><si><t>Hora</t></si><si><t>Consumo</t></si></sst>".getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
                z.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
                z.write(("<worksheet><sheetData>"
                        + "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"C1\" t=\"s\"><v>2</v></c></row>"
                        + "<row r=\"2\"><c r=\"A2\"><v>" + serial + "</v></c><c r=\"B2\"><v>0.0416666667</v></c><c r=\"C2\"><v>0.35</v></c></row>"
                        + "<row r=\"3\"><c r=\"A3\"><v>" + serial + "</v></c><c r=\"B3\" t=\"inlineStr\"><is><t>02:00</t></is></c><c r=\"C3\"><v>0.28</v></c></row>"
                        + "</sheetData></worksheet>").getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            var l = LectorConsumos.leerArchivo(f);
            Files.delete(f);
            igual(List.of(), l.errores());
            igual(2, l.registros().size());
            igual(1, l.registros().get(0).hora());
            igualNum("0.35", l.registros().get(0).kwh());
            igual(LocalDate.of(2026, 11, 1), l.registros().get(1).fecha());
            igual(2, l.registros().get(1).hora());
        });

        System.out.println("\n" + (total - fallos) + "/" + total + " pruebas correctas");
        System.exit(fallos == 0 ? 0 : 1);
    }
}
