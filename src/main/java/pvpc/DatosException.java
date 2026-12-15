package pvpc;

import java.util.List;

/**
 * Error de datos que se puede mostrar al usuario con el detalle exacto de cada
 * problema (fila, fecha u hora).
 */
public class DatosException extends Exception {

    private final List<String> errores;

    public DatosException(List<String> errores) {
        super(String.join("; ", errores));
        this.errores = List.copyOf(errores);
    }

    public DatosException(String error) {
        this(List.of(error));
    }

    public List<String> errores() {
        return errores;
    }
}
