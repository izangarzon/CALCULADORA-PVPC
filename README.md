# Calculadora PVPC 2.0TD (Java, sin dependencias externas)

## Versión web

La interfaz web está en `index.html`, `styles.css` y `app.js`. El servidor local
`server.js` evita problemas de CORS y envía el token a ESIOS desde el propio
servidor, sin guardarlo en disco.

```cmd
node server.js --token TU_TOKEN
```

También puedes definir `ESIOS_TOKEN` o `ESIOS_API_TOKEN` y arrancar con `node
server.js`. El token se queda en el servidor local; no se solicita ni se envía
desde el formulario web. Abre <http://localhost:3000> y carga el CSV junto con
los datos reales del contrato.

Proyecto autónomo para calcular el coste horario del PVPC y la factura completa a
partir de un CSV/XLSX de consumos. Usa el indicador oficial **1001** de ESIOS
(FEU PVPC 2.0TD), zona **8741 (Península)**, y convierte los precios de €/MWh a
€/kWh.

## Requisitos

- **JDK 17 o superior**. En este equipo está instalado Java 21.
- No hace falta instalar Maven ni librerías: solo se usa la biblioteca estándar.

### Si IntelliJ dice «JDK isn't specified for module»

Es un ajuste de IntelliJ, no un error del código. El JDK de este equipo está en
`C:\Program Files\Java\jdk-21.0.12`.

1. `File > Project Structure` (`Ctrl+Alt+Shift+S`).
2. `Platform Settings > SDKs > + > Add JDK…` y elige
   `C:\Program Files\Java\jdk-21.0.12`.
3. `Project > SDK`: selecciona ese JDK. `Language level`: `17`.
4. `Modules > [módulo] > Dependencies > Module SDK`: `Project SDK`.
5. `Apply` y `OK`, y luego `Build > Rebuild Project`.

Si el módulo aparece como `calculadora-pvpc` y no como `pvpc-java`, IntelliJ abrió
la carpeta como proyecto genérico. Ciérralo y ábrelo importando Maven: `File >
Open`, selecciona `pom.xml` y elige `Open as Project` (o clic derecho sobre
`pom.xml > Add as Maven Project`). IntelliJ trae Maven integrado; no hace falta
instalarlo.

## Estructura

```
CalculadoraPVPC/
├── run.cmd / run.ps1          ← compila y ejecuta
├── run-tests.cmd / .ps1       ← ejecuta las 14 pruebas
├── consumos_ejemplo.csv       ← ejemplo de un día completo
├── contrato_ejemplo.json      ← configuración de ejemplo (valores ficticios)
├── pom.xml                    ← proyecto para abrir en IntelliJ
└── src/
    ├── main/java/pvpc/        ← programa
    └── test/java/pvpc/        ← pruebas
```

## Ejecutar

1. Consigue un token gratuito de ESIOS en <https://www.esios.ree.es/es/token>.
2. Arranca el programa con el token (único argumento):

```cmd
run.cmd TU_TOKEN
```

3. El programa te pedirá por consola la ruta del CSV (salida normal, no error). Escribe el nombre o arrastra el archivo:

```text
Ruta del CSV: consumo-ejemplo-enero-2026.csv
```

4. Si no pasas --contrato, el programa te preguntará si usar contrato_ejemplo.json o te pedirá los datos del contrato por terminal (potencia, precios de potencia, alquiler, impuestos, IVA). Puedes guardar esos datos en mi_contrato.json para reutilizarlos.

También puedes pasarlo todo en una sola línea:

```cmd
run.cmd TU_TOKEN consumo-ejemplo-enero-2026.csv
```

Notas:
- No hace falta indicar fecha de inicio ni fin: se detectan automáticamente del CSV.
- El token no se guarda en archivos ni se muestra por pantalla.
- Formatos CSV admitidos: separado por ;, , o tabulador; coma/punto decimal; fecha+hora o fecha-hora ISO; cuartos de hora (se agregan a la hora).
- un.cmd funciona aunque la ejecución de scripts .ps1 esté bloqueada en Windows.
### Opciones

| Opción | Significado |
|---|---|
| `archivo.csv` / `archivo.xlsx` | Consumos horarios (si no se pasa, se pide por consola) |
| `--token TOKEN` | Token de ESIOS (obligatorio si no está en `ESIOS_TOKEN`) |
| `--contrato archivo.json` | Datos del contrato y fiscalidad (opcional; por defecto usa `contrato_ejemplo.json` si existe) |
| `--inicio AAAA-MM-DD` | Primer día del periodo (opcional; por defecto, la primera fecha del CSV) |
| `--fin AAAA-MM-DD` | Último día del periodo (opcional; por defecto, la última fecha del CSV) |
| `--salida archivo.csv` | Detalle horario de salida |
| `--refrescar` | Ignora la caché y vuelve a pedir precios a ESIOS |
| `--manual` | Leer consumos pegados por consola |

## Formato de consumos

Con cabecera `Fecha;Hora;Consumo (kWh)`:

```csv
Fecha;Hora;Consumo (kWh)
01/11/2026;00:00;0,35
01/11/2026;01:00;0,28
```

También se admite `FechaHora;Consumo`, separadores `;`, `,` o tabulador, coma o
punto decimal, y XLSX con fechas/horas numéricas de Excel.

## Qué hace

1. Lee y valida todos los registros.
2. Detecta fechas inválidas, consumos no numéricos o negativos, duplicados y horas
   ausentes.
3. Descarga los precios PVPC de ESIOS para el periodo.
4. Guarda la caché en `cache_precios/` **solo si el periodo está completo**.
5. Cruza cada consumo con el precio de su hora exacta.
6. Calcula energía, potencia, financiación del bono social, impuesto eléctrico,
   alquiler del contador e IVA.
7. Genera `detalle_horario.csv` con fecha local, UTC, kWh, precio y coste.
8. Si falta cualquier consumo o precio, **no muestra un total**: enumera las
   fechas y horas afectadas.

## Pruebas

```cmd
run-tests.cmd
```

Deben aparecer `14/14 pruebas correctas`. Cubren lectura de CSV/XLSX, errores por
fila, duplicados, cálculo horario, falta de precios, días de 23/25 horas, cambio
de hora, factura e importes.

## Aviso importante sobre `contrato_ejemplo.json`

Los valores de potencia, impuesto y alquiler del ejemplo son **ficticios** (de
hecho, los precios de potencia y alquiler están a `0.0`). Sustitúyelos por los de
tu factura real antes de usar el total. Los peajes, cargos, margen e impuestos
cambian con la normativa y deben verificarse contra el BOE/CNMC.

## Token y seguridad

- El token se lee de `ESIOS_TOKEN` o `ESIOS_API_TOKEN`.
- En la interfaz web se configura al iniciar `server.js` (`node server.js --token TU_TOKEN`) o mediante esas variables de entorno; no se pide en la página ni se envía desde el navegador.
- No se escribe en la caché, en el CSV de salida ni en los mensajes.
- No lo guardes en `contrato_ejemplo.json` ni lo subas a Git.
