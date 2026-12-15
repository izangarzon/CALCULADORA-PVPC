package pvpc;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Utilidades de fecha/hora para Europe/Madrid.
 *
 * <p>
 * Los días de cambio de hora no tienen 24 horas: el de primavera tiene 23 y el
 * de otoño tiene 25. Aquí se generan los instantes reales, de modo que las dos
 * horas 02:00 de octubre quedan como dos instantes distintos.
 * </p>
 */
public final class Tiempo {

    public static final ZoneId ZONA = ZoneId.of("Europe/Madrid");

    private static final DateTimeFormatter ETIQUETA =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private Tiempo() {
    }

    /**
     * Instantes de inicio de cada hora real del periodo, ordenados de más antiguo a
     * más reciente. Soporta días de 23, 24 y 25 horas.
     */
    public static List<Instant> horasPeriodo(LocalDate inicio, LocalDate fin) {
        List<Instant> horas = new ArrayList<>();
        for (LocalDate dia = inicio; !dia.isAfter(fin); dia = dia.plusDays(1)) {
            for (int hora = 0; hora < 24; hora++) {
                horas.addAll(instantes(dia, hora));
            }
        }
        horas.sort(Comparator.naturalOrder());
        return List.copyOf(horas);
    }

    /**
     * Instantes correspondientes a una fecha y una hora local. Normalmente hay uno;
     * en el cambio de otoño hay dos y en el de primavera la hora inexistente no
     * devuelve ninguno.
     */
    public static List<Instant> instantes(LocalDate fecha, int hora) {
        LocalDateTime local = fecha.atTime(hora, 0);
        List<ZoneOffset> offsets = ZONA.getRules().getValidOffsets(local);
        List<Instant> resultado = new ArrayList<>(offsets.size());
        for (ZoneOffset offset : offsets) {
            resultado.add(local.toInstant(offset));
        }
        resultado.sort(Comparator.naturalOrder());
        return List.copyOf(resultado);
    }

    /**
     * Etiqueta inequívoca para mostrar al usuario, con la abreviatura de la zona.
     */
    public static String etiqueta(Instant instant) {
        ZonedDateTime local = instant.atZone(ZONA);
        String sufijo = ZONA.getRules().isDaylightSavings(instant) ? "CEST" : "CET";
        return local.format(ETIQUETA) + " " + sufijo;
    }

    public static LocalDate diaLocal(Instant instant) {
        return instant.atZone(ZONA).toLocalDate();
    }

    public static int horaLocal(Instant instant) {
        return instant.atZone(ZONA).getHour();
    }
}
