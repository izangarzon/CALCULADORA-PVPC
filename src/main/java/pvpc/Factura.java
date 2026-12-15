package pvpc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cálculo de los conceptos de la factura a partir del coste horario de energía.
 *
 * <p>
 * Orden aplicado: energía + potencia + financiación del bono social forman la
 * base del impuesto eléctrico; después se suma el alquiler del contador para la
 * base del IVA. Los importes se redondean a 2 decimales (HALF_UP) línea a línea.
 * </p>
 *
 * <p><b>Aviso:</b> los precios de potencia e impuestos del contrato de ejemplo
 * son valores de demostración. Deben sustituirse por los de la factura real.</p>
 */
public final class Factura {

    public record Contrato(
            BigDecimal potenciaPuntaKw,
            BigDecimal potenciaValleKw,
            BigDecimal precioPotenciaPuntaEurKwDia,
            BigDecimal precioPotenciaValleEurKwDia,
            BigDecimal bonoSocialEurDia,
            BigDecimal impuestoElectricoPct,
            BigDecimal impuestoElectricoMinimoEurMwh,
            BigDecimal alquilerContadorEurMes,
            BigDecimal ivaPct) {
    }

    public record Resumen(
            BigDecimal energia,
            BigDecimal potencia,
            BigDecimal bonoSocial,
            BigDecimal impuestoElectrico,
            BigDecimal alquilerContador,
            BigDecimal baseIva,
            BigDecimal iva,
            BigDecimal total) {
    }

    private static final String[] OBLIGATORIOS = {
            "potencia_punta_kw",
            "potencia_valle_kw",
            "precio_potencia_punta_eur_kw_dia",
            "precio_potencia_valle_eur_kw_dia",
            "bono_social_eur_dia",
            "impuesto_electrico_pct",
            "alquiler_contador_eur_mes",
            "iva_pct"
    };

    private Factura() {
    }

    public static Contrato contratoDesdeJson(String json) throws DatosException {
        List<String> errores = new ArrayList<>();
        for (String clave : OBLIGATORIOS) {
            if (numero(json, clave) == null) {
                errores.add("Falta el campo obligatorio '" + clave + "' en el contrato");
            }
        }
        if (!errores.isEmpty()) {
            throw new DatosException(errores);
        }

        BigDecimal minimo = numero(json, "impuesto_electrico_minimo_eur_mwh");
        if (minimo == null) {
            minimo = new BigDecimal("0.5");
        }
        Contrato contrato = new Contrato(
                numero(json, "potencia_punta_kw"),
                numero(json, "potencia_valle_kw"),
                numero(json, "precio_potencia_punta_eur_kw_dia"),
                numero(json, "precio_potencia_valle_eur_kw_dia"),
                numero(json, "bono_social_eur_dia"),
                numero(json, "impuesto_electrico_pct"),
                minimo,
                numero(json, "alquiler_contador_eur_mes"),
                numero(json, "iva_pct"));
        if (contrato.potenciaPuntaKw().signum() < 0 || contrato.potenciaValleKw().signum() < 0) {
            throw new DatosException("Las potencias contratadas no pueden ser negativas");
        }
        return contrato;
    }

    public static Resumen calcular(BigDecimal costeEnergia, BigDecimal totalKwh, Contrato contrato, int dias)
            throws DatosException {
        if (dias <= 0) {
            throw new DatosException("El número de días facturados debe ser mayor que cero");
        }
        BigDecimal energia = redondear(costeEnergia);
        BigDecimal potencia = redondear(contrato.potenciaPuntaKw()
                .multiply(contrato.precioPotenciaPuntaEurKwDia())
                .add(contrato.potenciaValleKw().multiply(contrato.precioPotenciaValleEurKwDia()))
                .multiply(BigDecimal.valueOf(dias)));
        BigDecimal bono = redondear(contrato.bonoSocialEurDia().multiply(BigDecimal.valueOf(dias)));
        BigDecimal alquiler = redondear(contrato.alquilerContadorEurMes()
                .multiply(BigDecimal.valueOf(12))
                .divide(BigDecimal.valueOf(365), 10, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(dias)));

        BigDecimal baseIee = redondear(energia.add(potencia).add(bono));
        BigDecimal iee = redondear(baseIee.multiply(contrato.impuestoElectricoPct())
                .divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP));
        BigDecimal minimoIee = contrato.impuestoElectricoMinimoEurMwh()
                .multiply(totalKwh)
                .divide(BigDecimal.valueOf(1000), 10, RoundingMode.HALF_UP);
        if (minimoIee.compareTo(iee) > 0) {
            iee = redondear(minimoIee);
        }

        BigDecimal baseIva = redondear(baseIee.add(iee).add(alquiler));
        BigDecimal iva = redondear(baseIva.multiply(contrato.ivaPct())
                .divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP));
        BigDecimal total = redondear(baseIva.add(iva));
        return new Resumen(energia, potencia, bono, iee, alquiler, baseIva, iva, total);
    }

    private static BigDecimal redondear(BigDecimal valor) {
        return valor.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal numero(String json, String clave) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(clave)
                + "\"\\s*:\\s*(\"\\s*)?([-+]?\\d+(?:\\.\\d+)?)").matcher(json);
        if (!m.find()) {
            return null;
        }
        try {
            return new BigDecimal(m.group(2));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
