package pvpc;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Lee consumos horarios desde CSV o XLSX y los convierte a instantes UTC.
 *
 * <p>
 * Columnas admitidas: Fecha + Hora + Consumo, o FechaHora + Consumo. Se aceptan
 * coma o punto decimal, separadores ; , o tabulador, y XLSX con fechas/horas
 * numéricas de Excel.
 * </p>
 */
public final class LectorConsumos {

    public record Registro(LocalDate fecha, int hora, BigDecimal kwh) {
    }

    public record Lectura(List<Registro> registros, List<String> errores) {
    }

    public record Conversion(Map<Instant, BigDecimal> consumo, List<String> errores) {
    }

    private record Fila(int numero, List<String> campos) {
    }

    private record Columnas(int fecha, int hora, int consumo, int fechaHora) {
        boolean combinada() {
            return fechaHora >= 0;
        }
    }

    private static final DateTimeFormatter SALIDA_FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter[] FORMATOS_FECHA = {
            DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("d-M-uuuu").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("d/M/uu").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuu-M-d").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuu/M/d").withResolverStyle(ResolverStyle.STRICT)
    };

    private LectorConsumos() {
    }

    public static Lectura leerArchivo(Path archivo) throws IOException {
        String nombre = archivo.getFileName().toString().toLowerCase(Locale.ROOT);
        if (nombre.endsWith(".xlsx")) {
            return leerXlsx(archivo);
        }
        return leerTexto(Files.readString(archivo, StandardCharsets.UTF_8));
    }

    public static Lectura leerTexto(String texto) {
        List<Fila> filas = new ArrayList<>();
        String[] lineas = texto.replace("\uFEFF", "").split("\\R", -1);
        int primeraLinea = 0;
        while (primeraLinea < lineas.length && lineas[primeraLinea].isBlank()) {
            primeraLinea++;
        }
        if (primeraLinea == lineas.length) {
            return new Lectura(List.of(), List.of("El archivo está vacío"));
        }

        String delimitador = null;
        for (int i = primeraLinea; i < lineas.length; i++) {
            delimitador = detectarDelimitador(new String[]{lineas[i]});
            if (delimitador != null) {
                primeraLinea = i;
                break;
            }
        }
        if (delimitador == null) {
            String primera = lineas[primeraLinea];
            String muestra = primera.length() > 80 ? primera.substring(0, 80) + "..." : primera;
            return new Lectura(List.of(), List.of(
                    "No se detectó el separador de columnas (; , o tabulador).",
                    "Primera línea leída: " + muestra,
                    "Comprueba que has indicado el archivo CSV correcto (no el contenido pegado, ni un PDF)."));
        }
        for (int i = primeraLinea; i < lineas.length; i++) {
            String linea = lineas[i];
            if (!linea.isBlank()) {
                filas.add(new Fila(i + 1, parsearLinea(linea, delimitador)));
            }
        }
        if (filas.isEmpty()) {
            return new Lectura(List.of(), List.of("El archivo está vacío"));
        }
        return parsearFilas(filas);
    }

    private static Lectura parsearFilas(List<Fila> filas) {
        if (filas.isEmpty()) {
            return new Lectura(List.of(), List.of("El archivo está vacío"));
        }
        List<String> errores = new ArrayList<>();
        Fila cabecera = filas.get(0);
        Columnas columnas = detectarColumnas(cabecera.campos());
        int primeraFilaDatos = 1;

        if (columnas == null) {
            // Sin cabecera reconocible: se asume el orden Fecha, Hora, Consumo.
            if (cabecera.campos().size() >= 3) {
                columnas = new Columnas(0, 1, 2, -1);
                primeraFilaDatos = 0;
            } else if (cabecera.campos().size() >= 2) {
                columnas = new Columnas(-1, -1, 1, 0);
                primeraFilaDatos = 0;
            } else {
                return new Lectura(List.of(),
                        List.of("No se reconocen las columnas. Usa Fecha, Hora y Consumo (o FechaHora y Consumo)."));
            }
        }

        List<RegistroMinuto> leidos = new ArrayList<>();
        for (int i = primeraFilaDatos; i < filas.size(); i++) {
            Fila fila = filas.get(i);
            RegistroMinuto registro = parsearRegistro(fila, columnas, errores);
            if (registro != null) {
                leidos.add(registro);
            }
        }
        List<Registro> registros = agregarPorHora(leidos, errores);
        return new Lectura(List.copyOf(registros), List.copyOf(errores));
    }

    private static List<Registro> agregarPorHora(List<RegistroMinuto> leidos, List<String> errores) {
        if (leidos.isEmpty()) return List.of();
        boolean hayCuartos = leidos.stream().anyMatch(r -> r.fechaHora().getMinute() != 0);

        if (!hayCuartos) {
            // Modo horario: preservar comportamiento original (duplicados/ DST los gestiona aHorasUtc).
            List<Registro> salida = new ArrayList<>(leidos.size());
            for (RegistroMinuto r : leidos) {
                salida.add(new Registro(r.fechaHora().toLocalDate(), r.fechaHora().getHour(), r.kwh()));
            }
            return salida;
        }

        // Modo cuartos de hora: agregar a la hora.
        Map<LocalDateTime, BigDecimal> suma = new LinkedHashMap<>();
        Set<LocalDateTime> vistos = new HashSet<>();
        for (RegistroMinuto r : leidos) {
            if (!vistos.add(r.fechaHora())) {
                errores.add(formatoFechaHora(r.fechaHora()) + ": registro duplicado");
                continue;
            }
            LocalDateTime clave = r.fechaHora().withMinute(0).withSecond(0).withNano(0);
            suma.merge(clave, r.kwh(), BigDecimal::add);
        }
        List<Registro> salida = new ArrayList<>(suma.size());
        for (var e : suma.entrySet()) {
            salida.add(new Registro(e.getKey().toLocalDate(), e.getKey().getHour(), e.getValue()));
        }
        return salida;
    }

    private static String formatoFechaHora(LocalDateTime fechaHora) {
        return fechaHora.toLocalDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                + String.format(" %02d:%02d", fechaHora.getHour(), fechaHora.getMinute());
    }

    private static Columnas detectarColumnas(List<String> cabecera) {
        int fecha = -1;
        int hora = -1;
        int consumo = -1;
        int fechaHora = -1;
        for (int i = 0; i < cabecera.size(); i++) {
            String c = normalizar(cabecera.get(i));
            if (c.contains("fechahora") || c.contains("datetime") || c.contains("fechayhora")) {
                fechaHora = i;
            } else if (fecha < 0 && (c.contains("fecha") || c.equals("dia") || c.equals("date"))) {
                fecha = i;
            } else if (hora < 0 && (c.contains("hora") || c.equals("hour") || c.contains("intervalo"))) {
                hora = i;
            } else if (consumo < 0 && (c.contains("consumo") || c.contains("kwh") || c.contains("energia"))) {
                consumo = i;
            }
        }
        if (fechaHora >= 0 && consumo >= 0) {
            return new Columnas(-1, -1, consumo, fechaHora);
        }
        if (fecha >= 0 && hora >= 0 && consumo >= 0) {
            return new Columnas(fecha, hora, consumo, -1);
        }
        return null;
    }

    private record RegistroMinuto(LocalDateTime fechaHora, BigDecimal kwh, int fila) {}

    private static RegistroMinuto parsearRegistro(Fila fila, Columnas columnas, List<String> errores) {
        String textoKwh = campo(fila, columnas.consumo());
        BigDecimal kwh = parsearKwh(textoKwh);
        if (kwh == null) {
            errores.add("Fila " + fila.numero() + ": consumo no numérico '" + textoKwh + "'");
            return null;
        }
        if (kwh.signum() < 0) {
            errores.add("Fila " + fila.numero() + ": consumo negativo (" + kwh.toPlainString() + ")");
            return null;
        }

        LocalDateTime fechaHora;
        if (columnas.combinada()) {
            String texto = campo(fila, columnas.fechaHora());
            fechaHora = parsearFechaHora(texto);
            if (fechaHora == null) {
                errores.add("Fila " + fila.numero() + ": fecha y hora inválidas '" + texto + "'");
                return null;
            }
        } else {
            String textoFecha = campo(fila, columnas.fecha());
            LocalDate fecha = parsearFecha(textoFecha);
            if (fecha == null) {
                errores.add("Fila " + fila.numero() + ": fecha inválida '" + textoFecha + "'");
                return null;
            }
            String textoHora = campo(fila, columnas.hora());
            LocalDateTime hora = parsearHoraComoDateTime(fecha, textoHora);
            if (hora == null) {
                errores.add("Fila " + fila.numero() + ": hora inválida '" + textoHora
                        + "' (debe ser una hora completa entre 0 y 23, o cuartos de hora)");
                return null;
            }
            fechaHora = hora;
        }

        if (fechaHora.getSecond() != 0 || fechaHora.getNano() != 0 || (fechaHora.getMinute() % 15) != 0) {
            errores.add("Fila " + fila.numero() + ": la hora debe ser exacta o en cuartos de hora (00:00, 00:15, 00:30, 00:45), no '"
                    + fechaHora.toLocalTime() + "'");
            return null;
        }
        return new RegistroMinuto(fechaHora, kwh, fila.numero());
    }

    private static String campo(Fila fila, int indice) {
        if (indice < 0 || indice >= fila.campos().size()) {
            return "";
        }
        return fila.campos().get(indice).trim();
    }

    private static LocalDate parsearFecha(String texto) {
        String valor = texto == null ? "" : texto.trim();
        if (valor.isEmpty()) {
            return null;
        }
        // Fecha numérica de Excel (días desde 1899-12-30).
        if (valor.matches("\\d+(\\.\\d+)?")) {
            try {
                double serial = Double.parseDouble(valor);
                return LocalDate.of(1899, 12, 30).plusDays((long) Math.floor(serial));
            } catch (NumberFormatException | ArithmeticException ignored) {
                return null;
            }
        }
        for (DateTimeFormatter formato : FORMATOS_FECHA) {
            try {
                return LocalDate.parse(valor, formato);
            } catch (DateTimeParseException ignored) {
                // Se prueba el siguiente formato.
            }
        }
        return null;
    }

    private static LocalDateTime parsearFechaHora(String texto) {
        String valor = texto == null ? "" : texto.trim();
        if (valor.isEmpty()) {
            return null;
        }

        // ISO con offset/Z: 2026-01-01T00:00:00+01:00
        try {
            if (valor.endsWith("Z") || valor.matches(".*[T ].*([+-]\\d{2}:?\\d{2})$")) {
                OffsetDateTime odt = OffsetDateTime.parse(valor.replace(" ", "T"));
                return odt.toLocalDateTime();
            }
        } catch (Exception ignored) {
            // Se intenta el parseo manual.
        }

        String fecha = valor;
        String hora = null;
        int t = valor.indexOf('T');
        if (t > 0) {
            fecha = valor.substring(0, t);
            hora = valor.substring(t + 1);
        } else {
            int espacio = valor.lastIndexOf(' ');
            if (espacio > 0) {
                fecha = valor.substring(0, espacio);
                hora = valor.substring(espacio + 1);
            }
        }
        LocalDate dia = parsearFecha(fecha);
        Integer h = hora == null ? null : parsearHora(hora);
        if (dia == null || h == null) {
            return null;
        }
        return dia.atTime(h, 0);
    }

    private static Integer parsearHora(String texto) {
        String valor = texto == null ? "" : texto.trim();
        if (valor.isEmpty()) {
            return null;
        }
        // Intervalo "00:00-01:00": se usa la hora de inicio.
        int guion = valor.indexOf('-');
        if (guion > 0) {
            valor = valor.substring(0, guion).trim();
        }
        // Hora numérica de Excel (fracción del día). Si es 8, se interpreta como 8:00.
        if (valor.matches("\\d+(\\.\\d+)?") && valor.contains(".")) {
            try {
                double fraccion = Double.parseDouble(valor);
                if (fraccion < 0 || fraccion >= 1) {
                    return null;
                }
                int hora = (int) Math.round(fraccion * 24);
                return hora >= 0 && hora <= 23 ? hora : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        int hora;
        int minuto = 0;
        int segundo = 0;
        try {
            if (valor.contains(":")) {
                String[] partes = valor.split(":");
                if (partes.length < 1 || partes.length > 3) {
                    return null;
                }
                hora = Integer.parseInt(partes[0].trim());
                if (partes.length > 1) {
                    minuto = Integer.parseInt(partes[1].trim());
                }
                if (partes.length > 2) {
                    segundo = Integer.parseInt(partes[2].trim());
                }
            } else {
                hora = Integer.parseInt(valor);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        if (hora < 0 || hora > 23 || minuto != 0 || segundo != 0) {
            return null;
        }
        return hora;
    }

    private static LocalDateTime parsearHoraComoDateTime(LocalDate fecha, String texto) {
        String valor = texto == null ? "" : texto.trim();
        if (valor.isEmpty()) return null;
        int guion = valor.indexOf('-');
        if (guion > 0) valor = valor.substring(0, guion).trim();

        // Hora numérica de Excel (fracción del día): 0.041666.. = 01:00, 0.25 = 06:00
        if (valor.matches("\\d+(\\.\\d+)?") && valor.contains(".")) {
            try {
                double fraccion = Double.parseDouble(valor);
                if (fraccion < 0 || fraccion >= 1) return null;
                int totalMinutos = (int) Math.round(fraccion * 24 * 60);
                int hora = (totalMinutos / 60) % 24;
                int minuto = totalMinutos % 60;
                if (minuto % 15 != 0) return null;
                return fecha.atTime(hora, minuto);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        int hora;
        int minuto = 0;
        try {
            if (valor.contains(":")) {
                String[] partes = valor.split(":");
                if (partes.length < 1 || partes.length > 3) return null;
                hora = Integer.parseInt(partes[0].trim());
                if (partes.length > 1) minuto = Integer.parseInt(partes[1].trim());
                int segundo = partes.length > 2 ? Integer.parseInt(partes[2].trim()) : 0;
                if (segundo != 0) return null;
            } else {
                hora = Integer.parseInt(valor);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        if (hora < 0 || hora > 23 || minuto < 0 || minuto > 59) return null;
        if (minuto % 15 != 0) return null;
        return fecha.atTime(hora, minuto);
    }

    private static BigDecimal parsearKwh(String texto) {
        String valor = texto == null ? "" : texto.trim().replace(" ", "");
        if (valor.isEmpty()) {
            return null;
        }
        if (valor.contains(",") && valor.contains(".")) {
            valor = valor.replace(".", "").replace(',', '.');
        } else if (valor.contains(",")) {
            valor = valor.replace(',', '.');
        }
        try {
            return new BigDecimal(valor);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Convierte registros locales a instantes UTC. En el cambio de otoño asigna la
     * primera aparición de las 02:00 al offset anterior y la segunda al posterior.
     */
    public static Conversion aHorasUtc(List<Registro> registros) {
        Map<Instant, BigDecimal> consumo = new LinkedHashMap<>();
        List<String> errores = new ArrayList<>();
        Map<LocalDateTime, Integer> apariciones = new HashMap<>();

        for (Registro registro : registros) {
            LocalDateTime clave = registro.fecha().atTime(registro.hora(), 0);
            List<Instant> opciones = Tiempo.instantes(registro.fecha(), registro.hora());
            if (opciones.isEmpty()) {
                errores.add(SALIDA_FECHA.format(registro.fecha()) + " " + String.format("%02d:00", registro.hora())
                        + ": hora inexistente por cambio de horario");
                continue;
            }
            int indice = apariciones.merge(clave, 1, Integer::sum) - 1;
            if (indice >= opciones.size()) {
                Instant repetido = opciones.get(opciones.size() - 1);
                errores.add(Tiempo.etiqueta(repetido) + ": registro duplicado");
                continue;
            }
            Instant instant = opciones.get(indice);
            if (consumo.containsKey(instant)) {
                errores.add(Tiempo.etiqueta(instant) + ": registro duplicado");
            } else {
                consumo.put(instant, registro.kwh());
            }
        }
        return new Conversion(consumo, List.copyOf(errores));
    }

    private static String normalizar(String texto) {
        String sinAcentos = Normalizer.normalize(texto == null ? "" : texto, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        return sinAcentos.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String detectarDelimitador(String[] lineas) {
        for (String linea : lineas) {
            if (linea.isBlank()) {
                continue;
            }
            int puntoYComa = contarFueraDeComillas(linea, ';');
            int coma = contarFueraDeComillas(linea, ',');
            int tabulador = contarFueraDeComillas(linea, '\t');
            int maximo = Math.max(puntoYComa, Math.max(coma, tabulador));
            if (maximo == 0) {
                return null;
            }
            if (tabulador == maximo) {
                return "\t";
            }
            if (puntoYComa == maximo) {
                return ";";
            }
            return ",";
        }
        return null;
    }

    private static int contarFueraDeComillas(String linea, char buscado) {
        int contador = 0;
        boolean comillas = false;
        for (int i = 0; i < linea.length(); i++) {
            char c = linea.charAt(i);
            if (c == '"') {
                comillas = !comillas;
            } else if (c == buscado && !comillas) {
                contador++;
            }
        }
        return contador;
    }

    private static List<String> parsearLinea(String linea, String delimitador) {
        List<String> campos = new ArrayList<>();
        StringBuilder actual = new StringBuilder();
        boolean comillas = false;
        for (int i = 0; i < linea.length(); i++) {
            char c = linea.charAt(i);
            if (c == '"') {
                if (comillas && i + 1 < linea.length() && linea.charAt(i + 1) == '"') {
                    actual.append('"');
                    i++;
                } else {
                    comillas = !comillas;
                }
            } else if (!comillas && linea.startsWith(delimitador, i)) {
                campos.add(actual.toString());
                actual.setLength(0);
                i += delimitador.length() - 1;
            } else {
                actual.append(c);
            }
        }
        campos.add(actual.toString());
        return campos;
    }

    private static Lectura leerXlsx(Path archivo) throws IOException {
        List<Fila> filas = new ArrayList<>();
        try (ZipFile zip = new ZipFile(archivo.toFile())) {
            List<String> compartidas = leerCadenasCompartidas(zip);
            ZipEntry hoja = zip.getEntry("xl/worksheets/sheet1.xml");
            if (hoja == null) {
                hoja = zip.stream()
                        .filter(e -> e.getName().startsWith("xl/worksheets/") && e.getName().endsWith(".xml"))
                        .findFirst()
                        .orElse(null);
            }
            if (hoja == null) {
                return new Lectura(List.of(), List.of("El XLSX no contiene ninguna hoja de cálculo"));
            }
            Document doc = parsearXml(zip.getInputStream(hoja));
            NodeList rows = doc.getElementsByTagName("row");
            for (int i = 0; i < rows.getLength(); i++) {
                Element row = (Element) rows.item(i);
                int numeroFila = row.hasAttribute("r") ? Integer.parseInt(row.getAttribute("r")) : i + 1;
                NodeList cells = row.getElementsByTagName("c");
                Map<Integer, String> valores = new HashMap<>();
                int siguienteColumna = 0;
                for (int j = 0; j < cells.getLength(); j++) {
                    Element cell = (Element) cells.item(j);
                    int columna = cell.hasAttribute("r")
                            ? indiceColumna(cell.getAttribute("r"))
                            : siguienteColumna;
                    siguienteColumna = columna + 1;
                    valores.put(columna, valorCelda(cell, compartidas));
                }
                if (valores.isEmpty()) {
                    continue;
                }
                int max = valores.keySet().stream().max(Integer::compareTo).orElse(0);
                List<String> campos = new ArrayList<>();
                for (int c = 0; c <= max; c++) {
                    campos.add(valores.getOrDefault(c, ""));
                }
                filas.add(new Fila(numeroFila, campos));
            }
        }
        return parsearFilas(filas);
    }

    private static Document parsearXml(InputStream entrada) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(entrada);
        } catch (Exception e) {
            throw new IOException("No se pudo leer el XML interno del XLSX", e);
        }
    }

    private static List<String> leerCadenasCompartidas(ZipFile zip) throws IOException {
        ZipEntry entrada = zip.getEntry("xl/sharedStrings.xml");
        if (entrada == null) {
            return List.of();
        }
        Document doc = parsearXml(zip.getInputStream(entrada));
        NodeList items = doc.getElementsByTagName("si");
        List<String> cadenas = new ArrayList<>();
        for (int i = 0; i < items.getLength(); i++) {
            NodeList textos = ((Element) items.item(i)).getElementsByTagName("t");
            StringBuilder valor = new StringBuilder();
            for (int j = 0; j < textos.getLength(); j++) {
                valor.append(textos.item(j).getTextContent());
            }
            cadenas.add(valor.toString());
        }
        return cadenas;
    }

    private static String valorCelda(Element cell, List<String> compartidas) {
        String tipo = cell.getAttribute("t");
        if ("inlineStr".equals(tipo)) {
            NodeList textos = cell.getElementsByTagName("t");
            StringBuilder valor = new StringBuilder();
            for (int i = 0; i < textos.getLength(); i++) {
                valor.append(textos.item(i).getTextContent());
            }
            return valor.toString();
        }
        NodeList valores = cell.getElementsByTagName("v");
        if (valores.getLength() == 0) {
            return "";
        }
        String valor = valores.item(0).getTextContent();
        if ("s".equals(tipo)) {
            try {
                return compartidas.get(Integer.parseInt(valor.trim()));
            } catch (NumberFormatException | IndexOutOfBoundsException e) {
                return "";
            }
        }
        return valor;
    }

    private static int indiceColumna(String referencia) {
        int indice = 0;
        for (int i = 0; i < referencia.length(); i++) {
            char c = Character.toUpperCase(referencia.charAt(i));
            if (c < 'A' || c > 'Z') {
                break;
            }
            indice = indice * 26 + (c - 'A' + 1);
        }
        return Math.max(0, indice - 1);
    }
}
