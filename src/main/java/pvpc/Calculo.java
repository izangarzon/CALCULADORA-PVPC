package pvpc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Motor de cálculo del coste energético. Cruza cada consumo con el precio de su
 * hora exacta; nunca usa un precio medio ni sustituye horas ausentes.
 */
public final class Calculo {

    public record Linea(String local, Instant utc, BigDecimal kwh, BigDecimal precio, BigDecimal coste) {
    }

    public record Acum(BigDecimal kwh, BigDecimal coste) {
        Acum sumar(BigDecimal otrosKwh, BigDecimal otroCoste) {
            return new Acum(kwh.add(otrosKwh), coste.add(otroCoste));
        }
    }

    public record Resultado(
            List<Linea> lineas,
            BigDecimal totalKwh,
            BigDecimal totalCoste,
            BigDecimal precioMedio,
            Linea precioMin,
            Linea precioMax,
            Map<LocalDate, Acum> porDia,
            Map<Integer, Acum> porHoraDelDia,
            Map.Entry<LocalDate, Acum> diaMayor,
            Map.Entry<LocalDate, Acum> diaMenor) {
    }

    private Calculo() {
    }

    public static List<String> validarPeriodo(Map<Instant, BigDecimal> consumo, LocalDate inicio, LocalDate fin) {
        List<String> errores = new ArrayList<>();
        Set<Instant> esperadas = new LinkedHashSet<>(Tiempo.horasPeriodo(inicio, fin));
        for (Instant hora : esperadas) {
            if (!consumo.containsKey(hora)) {
                errores.add(Tiempo.etiqueta(hora) + ": falta el consumo de esta hora");
            }
        }
        for (Instant hora : consumo.keySet()) {
            if (!esperadas.contains(hora)) {
                errores.add(Tiempo.etiqueta(hora) + ": consumo fuera del periodo seleccionado");
            }
        }
        return List.copyOf(errores);
    }

    public static Resultado calcular(Map<Instant, BigDecimal> consumo, Map<Instant, BigDecimal> precios,
            LocalDate inicio, LocalDate fin) throws DatosException {
        List<Instant> horas = Tiempo.horasPeriodo(inicio, fin);
        List<String> errores = new ArrayList<>();
        for (Instant hora : horas) {
            if (!consumo.containsKey(hora)) {
                errores.add(Tiempo.etiqueta(hora) + ": falta el consumo de esta hora");
            }
            if (!precios.containsKey(hora)) {
                errores.add(Tiempo.etiqueta(hora) + ": falta el precio PVPC de esta hora");
            }
        }
        if (!errores.isEmpty()) {
            throw new DatosException(errores);
        }

        List<Linea> lineas = new ArrayList<>(horas.size());
        BigDecimal totalKwh = BigDecimal.ZERO;
        BigDecimal totalCoste = BigDecimal.ZERO;
        Map<LocalDate, Acum> porDia = new LinkedHashMap<>();
        Map<Integer, Acum> porHora = new LinkedHashMap<>();

        for (Instant hora : horas) {
            BigDecimal kwh = consumo.get(hora);
            BigDecimal precio = precios.get(hora);
            BigDecimal coste = kwh.multiply(precio);
            Linea linea = new Linea(Tiempo.etiqueta(hora), hora, kwh, precio, coste);
            lineas.add(linea);
            totalKwh = totalKwh.add(kwh);
            totalCoste = totalCoste.add(coste);

            LocalDate dia = Tiempo.diaLocal(hora);
            porDia.merge(dia, new Acum(kwh, coste), (a, b) -> a.sumar(b.kwh(), b.coste()));
            int horaDelDia = Tiempo.horaLocal(hora);
            porHora.merge(horaDelDia, new Acum(kwh, coste), (a, b) -> a.sumar(b.kwh(), b.coste()));
        }

        Linea minimo = lineas.stream().min(Comparator.comparing(Linea::precio)).orElse(null);
        Linea maximo = lineas.stream().max(Comparator.comparing(Linea::precio)).orElse(null);
        BigDecimal medio = totalKwh.signum() == 0
                ? null
                : totalCoste.divide(totalKwh, 10, RoundingMode.HALF_UP);

        Map.Entry<LocalDate, Acum> mayor = null;
        Map.Entry<LocalDate, Acum> menor = null;
        for (Map.Entry<LocalDate, Acum> entrada : porDia.entrySet()) {
            if (mayor == null || entrada.getValue().coste().compareTo(mayor.getValue().coste()) > 0) {
                mayor = Map.entry(entrada.getKey(), entrada.getValue());
            }
            if (menor == null || entrada.getValue().coste().compareTo(menor.getValue().coste()) < 0) {
                menor = Map.entry(entrada.getKey(), entrada.getValue());
            }
        }

        return new Resultado(List.copyOf(lineas), totalKwh, totalCoste, medio, minimo, maximo,
                Map.copyOf(porDia), Map.copyOf(porHora), mayor, menor);
    }
}
