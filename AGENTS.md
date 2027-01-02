# Contexto para agentes de IA

Fichero canónico de contexto del proyecto. Si trabajas sobre este repositorio
con un asistente de IA, lee esto antes de tocar código.

Léelo entero: la mayoría de reglas de aquí existen porque **ya se rompieron
una vez**, y casi ninguna de esas roturas daba error. Ver
[HISTORIAL.md](HISTORIAL.md).

## Qué es

Gestor de finanzas personales de **un solo usuario**. Importa extractos
bancarios en CSV, los clasifica con Google Gemini y lleva cuentas,
presupuestos, metas, transferencias, gastos recurrentes y deudas.

| Capa | Tecnología | Dónde |
|---|---|---|
| Frontend | JavaScript sin framework, módulos ES | `frontend/public/` |
| Servidor estático | Express | `frontend/index.js` |
| Backend | Java 21, Spring Boot 4.1 | `backend-java/` |
| Base de datos | PostgreSQL 17 | `backend-java/init.sql` |

Backend en el puerto **8000** (no 8080). Frontend en el 3000.

## Comandos

```bash
docker compose up -d --build          # levantar todo
docker compose up -d --build backend  # aplicar cambios de Java
docker compose logs -f backend        # logs
scripts\backup.bat                    # copia de la base de datos (backup.sh fuera de Windows)
scripts/migrate.sh                    # aplica las migraciones pendientes (copia antes; --estat para ver cuáles)

cd backend-java && ./gradlew test              # 370 unitarios, sin Docker
cd backend-java && ./gradlew integrationTest   # 293, requieren Docker
cd frontend && npm test                        # 160
cd frontend && npm run test:navegador          # todas las vistas en un navegador (ver abajo)
```

**La prueba de navegador** (`frontend/e2e/navegador.mjs`) entra, importa el
extracto de ejemplo y recorre todas las vistas y formularios en claro y en
oscuro: falla con errores de JavaScript, peticiones que fallan, violaciones de
la política de seguridad o textos con poco contraste. La ejecuta el CI en cada
PR contra una base de datos nueva. **Importa movimientos**: en local, solo
contra una base de datos de prueba (`E2E_BASE_DE_DADES_DE_PROVA=si`), nunca
contra la de tus finanzas.

**Ejecuta los tests antes de dar nada por terminado.** El backend hay que
reconstruirlo para ver cambios de Java; el frontend se sirve desde disco y basta
recargar.

**Los de integración también en local.** `build.gradle` le pregunta a Docker qué
versión de API exige y ajusta el cliente si hace falta: docker-java pide la 1.43
y no la negocia, y los Docker Desktop recientes la rechazan con un 400, de modo
que Testcontainers concluía que no había Docker y fallaban todos de golpe. Si
alguna vez vuelven a fallar todos a la vez sin tocar nada, mira ahí antes que en
el código.

---

## Reglas que no se pueden saltar

### 1. Los nombres de los campos JSON son un contrato

Las entidades exponen nombres en catalán y `snake_case` vía `@JsonProperty`,
distintos de los campos Java:

| Java | JSON |
|---|---|
| `Account.currentBalance` | `saldo_actual` |
| `Transaction.amount` | `cost` |
| `FinancialGoal.targetAmount` | `quantitat_objectiu` |
| `Transfer.amount` | `import` |
| `Debt.amount` | `import` |
| `TransactionPart.amount` | `import` |
| `Transaction.debt` | `deute_id` (solo el id) |
| `Transaction.debtReceipt` | `deute_rebut` (el día del recibo que paga) |
| `Transaction.counterpartAccount` | `compte_contrapart_id` (solo el id) |
| `ImportRule.transferAccount` | `compte_traspas_id` (solo el id) |

**Dos excepciones que hay que recordar:**

- `Settings` **no** lleva `@JsonProperty`: se serializa en camelCase
  (`userName`, `notificationsExpenses`).
- `Transfer` expone las cuentas como `sourceAccount` y `destinationAccount`
  —los nombres de campo Java—, **no** `account_origen_id`, que son los nombres
  de las columnas.

Un campo mal escrito en el frontend **no da error**: en JavaScript es
`undefined` y se renderiza como cero o rompe en silencio. Fue la causa de casi
todos los fallos graves del proyecto.

Si cambias un nombre, cambia también el frontend que lo lee y
`JsonContractTest`. Si ese test falla, **no ajustes la expectativa**: arregla el
frontend.

### 2. El dinero es `BigDecimal`, nunca `double`

`BigDecimal` en Java, `NUMERIC(15,2)` en PostgreSQL. Usa `add`, `subtract` y
`compareTo`. Nunca `==` ni aritmética de coma flotante.

Con `double`, un saldo real llegó a ser `112.97000000000018`.

### 3. Los valores por defecto van en `@PrePersist`

Nunca como inicializadores de campo:

```java
private BigDecimal currentBalance;          // ✅
private BigDecimal currentBalance = ZERO;   // ❌

@PrePersist
void applyDefaults() {
    if (currentBalance == null) currentBalance = BigDecimal.ZERO;
}
```

Jackson construye la entidad con el constructor vacío y luego asigna solo lo
que venga en la petición. Con un valor por defecto en la declaración, una
actualización parcial llega con ese valor y no con `null`, y **es imposible
distinguir "no me han enviado el campo" de "me lo quieren poner a cero"**.
Editar una cuenta le borraba el saldo por esto.

Por lo mismo, las actualizaciones parciales comprueban `if (campo != null)`
antes de asignar.

### 4. Lo que mueve dinero es `@Transactional` y relanza excepciones

Tocan saldos `POST /transfers`, `DELETE /transfers/{id}`, `POST /confirm-upload`,
la consulta de un banco conectado,
`POST /recurring/process` y el alta, edición y borrado de un movimiento. Un traspaso entre cuentas mueve
las dos.

```java
} catch (Exception e) {
    throw new MiExcepcion(e.getMessage());   // ✅ hace rollback
    // return ResponseEntity.internalServerError()...  ❌ no lo hace
}
```

Capturar la excepción y devolver un `ResponseEntity` **impide el rollback**,
que es justo lo que hace falta cuando el dinero ya se movió.

**Qué mensaje de error llega al navegador.** Las validaciones propias se lanzan
como `IllegalArgumentException` o `IllegalStateException`, con un texto pensado
para el usuario, y ese texto llega. Cualquier otra excepción lleva detalles
internos (tablas, consultas, clases): va al log del backend y al navegador le
llega un mensaje genérico con una **referencia** que también sale en el log. No
devuelvas `exception.getMessage()` directamente desde un `catch (Exception)`;
pasa por `ClientErrors.messageFor`.

Lo que no existe se lanza como **`NotFoundException("el moviment", id)`**, que
dice qué falta. **`ApiErrorHandler`** convierte todo en el mismo JSON
(`status`, `message`, `path`) con su código: 404, 400, 409, 500… Por eso **un
controlador no captura `RuntimeException` para devolver un 404 vacío**: cuatro
lo hacían, y cualquier fallo salía en pantalla como «Not Found». Una ruta que el
backend no conoce dice que hay que reconstruirlo, que es lo que pasa cuando el
frontend (servido desde el disco) es más nuevo que él.

Borrar una transferencia **revierte** los saldos; no basta con borrar la fila.

La pantalla Transferencias ya no usa `POST /transfers`: crea un movimiento con
`compte_contrapart_id` (regla 8). La tabla `transfers` solo guarda las de antes.

### 5. Frontend: tres cosas prohibidas

```javascript
fetch(`${API_URL}/algo`)                  // ❌ no envía la cookie de sesión
apiFetch('/algo')                         // ✅

container.innerHTML = `<td>${t.empresa}</td>`              // ❌ XSS
container.innerHTML = `<td>${escapeHtml(t.empresa)}</td>`  // ✅

<button onclick="borrar(${id})">                       // ❌ se rompe con O'Brien
<button data-action="delete" data-id="${id}">          // ✅ delegación
```

Los datos vienen del CSV del banco y de la respuesta de Gemini: **no son de
confianza**.

Tampoco construyas clases de Tailwind en tiempo de ejecución: `bg-${color}-500`
no existe, hay que enumerarlas. Y si usas una clase nueva, ejecuta
`npm run build:assets`: Tailwind está compilado en `public/css/tailwind.css`, y
sin regenerarlo la clase no tiene estilo (lo vigila `test/assets.test.js`).
Nada se carga desde un CDN: tampoco Chart.js, que se copia a `public/vendor/`
con el mismo comando.

`frontend/test/contract.test.js` vigila estas cuatro reglas y falla si vuelven.

### 6. El esquema no se genera solo

`ddl-auto=validate`. Hibernate comprueba que las tablas cuadren con las
entidades y **falla al arrancar** si no.

- Instalación nueva → `backend-java/init.sql`, que es la fuente de verdad.
- Instalación existente → un fichero nuevo en `backend-java/migrations/`, que
  aplica `scripts/migrate.sh` junto con cualquier otro pendiente.

`migrate.sh` apunta lo aplicado en `schema_migrations`. Una base de datos que no
tiene esa tabla recibió las migraciones a mano: el script mira el esquema y da
por aplicadas las que ya se ven (la 001–012 tienen su comprobación). Por eso
**una migración nueva tiene que poder aplicarse dos veces sin efecto**
(`IF NOT EXISTS`, `ON CONFLICT DO NOTHING`): si alguien la aplicó a mano, el
script la volverá a pasar. Aplicarlas a mano una a una fue como una instalación
se quedó sin la 010 sin que nada lo dijera, y con comillas dobles el comando ni
siquiera funcionaba en el Mac.

**Si tocas una entidad, toca `init.sql` en el mismo cambio.** Los tests de
integración levantan la base de datos desde ese fichero, así que una
divergencia hace fallar toda la suite. Así se descubrió que faltaba la tabla
`settings` y que las claves primarias tenían el tipo equivocado.

### 7. Las categorías son un árbol y las transacciones van a hojas

`Category.parent_id` define grupos y hojas. **Un movimiento asignado a un grupo
se contaría dos veces**: por sí mismo y al agregar sus hijos. El backend lo
rechaza al confirmar una importación; el frontend no debe ofrecer grupos donde
se elige la categoría de un movimiento. Los desplegables salen de
`categoryOptions.js`, que solo ofrece hojas salvo que se le pida lo contrario:
no montes uno a mano.

`tipus_cost` (`FIXED`/`VARIABLE`) **significa dos cosas distintas según dónde
esté**, y confundirlas es fácil:

- En una **hoja**, cómo se mide: un fijo entra por su prorrateo y un variable
  por su gasto real. `null` cuenta como variable.
- En un **bloque** de primer nivel, a qué sección va: `FIXED`, `VARIABLE` o
  `INCOME`. A `null`, se deduce: es fijo si todas sus hojas lo son. `INCOME`
  nunca se deduce: se declara.

Por eso un bloque fijo puede tener hojas variables dentro (el alquiler no se
mueve, la luz sí). Para vaciar el campo hace falta el centinela `AUTO`: una
actualización parcial no distingue «vacío» de «no enviado».

**`INCOME` cambia qué se mide**: las hojas de un bloque de ingresos suman los
movimientos de entrada, no los de gasto. Con el filtro de gasto sumaban siempre
cero.

**«Estalvi i inversió» (`SAVINGS`) se reparte del mismo bote que los
variables**: de lo que sobra de los fijos se reparten porcentajes, y el ahorro
es uno. Una sección que se repartía *antes* de los variables se probó y se quitó
(migraciones 014 y 016); la de ahora (018) comparte el bote y solo cambia cómo
se mide. No la saques del bote común sin preguntar.

**Qué es cada línea (ingreso, gasto, ahorro o nada) lo decide solo
`MoneyFlows`**, y lo usan el presupuesto, Análisis y el tablero (que pide sus
números a `GET /analytics/overall` en vez de calcularlos). Antes cada pantalla
tenía su criterio y 300 € a Estalvis salían como ahorro en una y como gasto en
otra. **No vuelvas a filtrar líneas por tu cuenta** para sumar ingresos, gastos
o ahorro: pasa por `MoneyFlows`.

**La pestaña Presupuesto de Análisis no tiene fórmula propia**:
`BudgetReviewService` compara el resumen mensual del presupuesto con lo que ha
pasado de verdad (`caixa_real`), y `BudgetAdviceService` saca de él la
previsión del mes y las propuestas; `DecisionsService` (pestaña Decisiones), las
partidas del simulador y lo que sube. Si cambias cómo se calcula el
presupuesto, cambia ahí, no en la comparación.

**Manda la categoría.** Lo que va a Estalvi i inversió es ahorro, esté marcado
como traspaso o no, neto de lo que vuelve; en un traspaso manda el sentido del
dinero (`InternalTransferService.savingsDirection`), no el tipus del movimiento.
Solo lo que se paga **desde una cuenta de ahorro** a un tercero —el regalo con
la tarjeta de Trade Republic— es **gasto del fondo**: gasto en Análisis,
aparte en el presupuesto (`gastat_del_fons`) y no resta de «Sin destinar». Un
regalo pagado desde Principal con una categoría de ahorro cuenta como ahorro (el
usuario lo aceptó: las compras van en una categoría de gasto). «Altres», donde
caen los movimientos sin categoría, está en Gast mensual: dentro de un bloque de
ahorro contaría como ahorro. El código la busca por el nombre
(`Category.UNCATEGORIZED`): no se puede renombrar, borrar ni convertir en grupo.

**Una categoría con movimientos no pasa a ser un grupo en silencio**: el backend
responde 409 con la pregunta y, con `moure_moviments=true`, los pasa a la
subcategoría nueva. Las reglas de importación guardan el nombre de la categoría:
al renombrarla se renombran con ella.

**Lo que se reparte es la suma de los ingresos**, no el sueldo: el sueldo es un
bloque de ingreso más. Cada hoja aporta el **mayor** entre su previsión y lo
recibido — sumarlos contaría la misma nómina dos veces. El sueldo de referencia
solo actúa de respaldo cuando no hay sección de ingresos.

**Fijar el sueldo de un mes pone la misma cifra como previsión de la nómina**
de ese mes (la hoja de ingresos llamada «Nòmina», «Sou», «Sueldo»…). Si ya hay
un presupuesto de la nómina más largo que cubre el mes, no se toca: se sumaría.

El reparto es **en cascada**: un `percentatge` es del bote del nivel de encima,
**no del total**. Ver [ARQUITECTURA.md](ARQUITECTURA.md).

**Las recurrentes de una hoja son su previsión**, y hacen de plantilla de cada
mes: en una hoja fija son además lo que cuesta; en una variable, el tope con el
que se compara lo gastado; en una de ingresos, lo que se espera cobrar. Por eso
una recurrente va siempre a una hoja de su sentido (lo valida
`requireRecurringCategory`): en un bloque o en el sentido contrario no contaba
en ningún sitio y nada lo decía. Un cambio vale **desde un mes en adelante**: no se
modifica la fila, se cierra la versión vieja (`vigent_fins`) y se abre otra
(`vigent_des_de`). Todo lo que lea recurrentes para un mes tiene que filtrar
por esa vigencia; si no, las dos versiones sumarían. La fecha siguiente se
calcula con `advanceNextDate`, que respeta `dia_carrec`; con `plusMonths` uno del
31 acababa en el 28. Un importe puesto en el
presupuesto de un mes solo vale para ese mes.

### 8. Un traspaso entre tus cuentas no es ni gasto ni ingreso

Con varias cuentas, el mismo euro aparece en dos extractos. Un movimiento con
`compte_contrapart_id` es un **traspaso**: el dinero sigue siendo tuyo, y lo que
cuenta es lo que se hace con él.

- **Entre cuentas del día a día** (Principal → Revolut) no cuenta: se guarda
  con `exclos_pressupost`. Cuenta lo que se paga desde Revolut, cada pago en su
  categoría.
- **Hacia una cuenta de ahorro** (tipo `AHORRO` o `INVERSIONES`, como Trade
  Republic) cuenta, en su categoría (Estalvis). Lo que vuelve de ella resta de
  esa categoría y no es ingreso.

Se guarda **una fila por traspaso**, y mueve el saldo de **las dos cuentas**
(`InternalTransferService`). La línea del otro extracto es el mismo dinero: al
importarlo se reconoce (mismo importe, sentido contrario, ±3 días) y sale
desmarcada. Importarla otra vez movería el saldo dos veces.

Si las dos patas ya estaban guardadas como movimientos normales (un gasto en
una cuenta y un ingreso en otra), **se juntan en un solo traspaso**: queda la
salida y la entrada se borra, y los saldos no cambian. Transacciones lista los
pares sin marcar (`GET /traspassos/sense-marcar`) y el usuario decide
(`POST /traspassos/ajuntar`): es una propuesta, no una certeza. Al marcar un
traspaso (alta, edición o una regla al confirmar), la otra pota sin marcar se
junta sola, porque si no el saldo se movería dos veces.

**Análisis y tablero cuentan solo ingresos y gastos de verdad**, con
`MoneyFlows`: ni los traspasos entre cuentas del día a día ni lo marcado como
«no comptar»; los de ahorro, como ahorro.

Antes la regla era «una vez sale de la cuenta principal, ya está contado», y lo
que se pagaba desde Revolut se marcaba como no contado. Servía para el ahorro,
pero cada pago desde Revolut perdía su categoría. `exclos_pressupost` sigue
existiendo para lo que no es ni gasto ni ingreso y no es un traspaso, y lo
descuentan `spentIn` e `incomeIn`.

La identidad de un movimiento importado es **hash + cuenta**, no solo el hash: un
traspaso deja el mismo importe el mismo día en dos extractos y la segunda pata se
descartaba como duplicada. De dos líneas idénticas del mismo fichero, la segunda
lleva su número en el hash (`repeticio_fitxer`): no lo pierdas entre la revisión y
la confirmación.

Lo que el hash no ve lo propone `RepeatedTransactionService`: un gasto apuntado a
mano (o generado por un recurrente) que luego llega en el extracto (misma cuenta,
importe y tipo, ±3 días) y el mismo extracto bajado en otro formato. En la
revisión la línea sale desmarcada y dice a cuál se parece (`possible_repetit`,
solo de lectura); los ya guardados salen en Transacciones
(`GET /gastos/possibles-repetits`). **Nunca se borra ni se descarta solo**: dos
cafés del mismo precio pueden ser dos cafés. Dos líneas iguales del mismo fichero
son dos movimientos de verdad y no se avisan.

### 9. Cada banco exporta a su manera

El lector **deduce el formato de la cabecera**, no se le pregunta a quien sube
el fichero. Hoy entiende tres: el clásico (`Fecha;Concepto;Importe`; el
separador se deduce de la cabecera, normalmente `;`), el de Revolut y el de Trade
Republic (los dos con `,` y campos entre comillas). Tres trampas de Revolut,
todas descubiertas leyendo un extracto real:

- **El importe no es solo `Montante`.** La comisión va aparte, y una fila de
  mantenimiento trae `Montante=0` y `Comissão=4.99`: leyendo solo el primero,
  ese gasto entraba como cero euros. El movimiento real es la resta.
- **Hay dos fechas.** Un pago puede empezar un día y completarse otro; el saldo
  se mueve el segundo, así que manda `Data de Conclusão`.
- **No todo está hecho.** Revolut exporta también pendientes y revertidos.
  Importarlos movería saldos de dinero que no se movió.

Y dos de Trade Republic (se reconoce por `transaction_id` y `account_type`):

- **El importe es formato de máquina** (`-553.330000`). Se lee tal cual, no con
  el lector heurístico de los demás: `500.000` serían 500 €, no medio millón.
- **Comprar o vender valores no se importa** (categoría `TRADING`): es dinero
  que pasa de efectivo a inversión dentro de la misma cuenta. Los dividendos e
  intereses sí. La comisión y el impuesto van en columnas aparte y se restan.

**Un fichero que no se puede leer es culpa del fichero**: el lector lanza una
`InvalidInputException` que dice, en el idioma de quien importa, la línea, qué
se esperaba y qué formatos sabe leer. Nunca deja escapar la `CSVException` de commons-csv, que
acababa en «Error intern» y una traza al log. `ClientErrors` apunta también
estos errores del usuario en una línea `WARN`, con el fichero y la causa técnica.

**Los bancos conectados (`bank/`, Enable Banking) son otra entrada del mismo
camino**: `BankStatementReader` da las mismas líneas que un CSV y pasan por
`StatementImportService` y `TransactionLedger`. No hagas otro. Cuatro cosas que
no se ven:

- **Se guarda solo lo que está claro.** Lo que parece repetido, sin concepto, en otra moneda o con categoría dudosa queda en
  `bank_lines` como `PENDING` y no mueve ningún saldo hasta que se revisa. Aquí
  nadie mira antes de guardar: ante la duda, a revisar.
- **`bank_lines` recuerda cada línea vista**, también la descartada y la que el
  usuario borró después. Sin eso, volvería en la consulta siguiente.
- **La otra mitad de un traspaso ya guardado se cierra sola** (`settleTransferLegs`),
  salvo que haya otra línea igual esos días: el traspaso solo puede explicar una.
- **Un pago con tarjeta puede llegar dos veces**, como autorización y como cargo,
  con textos distintos. Por eso `RepeatedTransactionService` es más estricto con
  las líneas de una conexión (`fromConnection`).
- **La clave privada vive en `secrets/`**, fuera de git, y solo la lee
  `EnableBankingKey`. Ningún mensaje de error ni log la repite, ni tampoco lo que
  responde el banco. Los tests usan `support/FakeEnableBanking`: nunca se llama al
  de verdad.

**Lo que el usuario decide para un comercio se recuerda** (`CategoryMemory`), en los
CSV y en los bancos conectados. Sale de los movimientos guardados, no de una tabla
aparte, y el orden es: IA, después esta memoria, después las reglas.

- Solo aprende de `categoria_decidida`: confirmar un extracto, apuntar un
  movimiento o corregir su categoría. **Nunca de lo que la IA guardó sola**: un
  error suyo se repetiría para siempre. Si añades otra forma de elegir categoría,
  llama a `CategoryMemory.decidedByUser`.
- Una corrección manda desde ese momento. Si un comercio va a varias categorías, no
  se adivina: queda como dudoso.

La revisión enseña de entrada **solo lo dudoso** (`needsLook`); lo demás está a un
clic y se confirma igual. No escondas ahí nada que salga desmarcado.

Las **reglas de importación** (`import_rules`) miran el concepto original y
marcan solos los movimientos que no deben contar. Se aplican **después** de la
IA —una regla es una decisión explícita del usuario y manda sobre lo que
adivine el modelo— y **antes** de la pantalla de revisión, para que se vea lo
que han hecho y se pueda deshacer fila a fila.

### 10. La IA no decide sobre el dinero

Gemini solo puede fijar empresa, categoría y descripción. **El importe, la
fecha, el tipo y el hash de verificación se conservan siempre del CSV.**

Si devuelve un número de filas distinto del enviado, se descarta la
clasificación entera. La respuesta llega con Spring AI como una lista del record
`TransactionClassification`, que no tiene ni importe ni fecha: lo que no está no
se puede aplicar por error. Si la confianza en la categoría es baja (< 0,6), la
revisión pide comprobarla (`categoria_dubtosa`, que no se guarda). Sin `GEMINI_API_KEY` la importación funciona igual, sin
clasificar, y el resto del backend también: sin clave, Spring AI se queda sin
modelo de chat (`config/ModelsWithoutKey`) y el asistente dice que no está
configurado.

### 11. Un préstamo no es ni ingreso ni gasto, y cada euro cuenta una vez

Un préstamo tiene tres movimientos: la entrada, lo que se compra con ella y las
devoluciones. La compra cuenta siempre. De los otros dos, **o cuentan los dos o
no cuenta ninguno**: excluir la entrada y contar las devoluciones cuenta la
compra dos veces, y lo contrario regala el dinero.

Se eligió que cuenten los dos. La entrada va a la hoja «Préstecs rebuts» de
Ingressos —no a la nómina— y ensancha el bote de ese mes; las devoluciones van
a «Pagament de deutes». Así el coste llega con las cuotas, que es cuando sale
del sueldo. Si el dinero prestado no se gasta, se marcan como excluidas la
entrada y las devoluciones.

`debts` solo lleva quién debe qué y cómo se devuelve. **Lo devuelto no se
guarda**: sale de los movimientos con `deute_id`, en el sentido de devolución
(salidas si lo debo, entradas si me lo deben). Una tabla de pagos aparte
duplicaría cada línea del extracto.

Los recibos van **por mes, no por día**: el del mes en curso «toca» y solo se
atrasa cuando el mes acaba. Cada pago paga el recibo que se eligió
(`deute_rebut`) o el primero sin pagar; lo que sobra **acorta el final**, no
adelanta los meses siguientes, y una diferencia de céntimos da el recibo por
pagado. Un recibo se puede saltar (pasa al final) o descontar de la deuda
(`debt_removed_receipts`). Todo eso lo decide `RepaymentSchedule`: no lo repitas
en otro sitio.

Las cuotas pactadas de lo que debo se reservan solas en el plan de la hoja que
diga la deuda (`quotes_deutes`): lo que vale el recibo de ese mes. Lo que me deben no se reserva ni se prevé: un dinero que no ha
llegado no ensancha el bote.

**Un gasto compartido es la otra opción**: la cena de 40 € entre cuatro que
pago yo y los Bizums que me devuelven la parte. No cuenta ni lo que adelanto ni
lo que me devuelven: el pago se divide en mi parte (cuenta) y la que me deben
(excluida, vinculada a una deuda «me deben»), y los Bizums van excluidos y
vinculados a la misma deuda. El reparto es por persona: una deuda por cada una,
con su importe, y cada Bizum a la deuda de quien lo envía. Lo hace
`SharedExpenseService`, desde Transacciones o en la revisión de un extracto; no
lo montes a mano con otro criterio.

Marcar una deuda como pagada a mano (`saldat_a_ma`) no crea ningún movimiento:
deja el pendiente a 0 y deja de reservar la cuota. No lo «arregles» inventando
un ingreso o un pago para que cuadre.

### 12. De un movimiento dividido mandan las partes: suma líneas, no movimientos

Un movimiento puede dividirse en partes (`transaction_parts`), cada una con su
categoría, su «no cuenta» y su deuda. El movimiento no se toca: el saldo se
mueve una vez, por el total, y el hash sigue identificando la línea del
extracto. Las partes **suman exactamente el importe**; con un céntimo de
diferencia, el presupuesto y la cuenta dejarían de cuadrar.

Cuando hay partes, la categoría, el excluido y la deuda del movimiento **dejan
de contar**. Por eso todo lo que sume dinero por categoría o por deuda pasa por
`TransactionLines`, que da una línea por movimiento o una por parte. **Sumar
`transactionRepository.findAll()` directamente funciona hasta el día que se
divide algo**, y entonces ese movimiento cuenta entero en su categoría de antes,
sin ningún error que avise. Lo usan el presupuesto, las deudas y el análisis (y
el tablero, a través de él).

Un movimiento dividido no puede cambiar de importe sin cambiar sus partes, ni
llevar la deuda en el movimiento: el vínculo es de la parte.

Se puede dividir al importar: las partes viajan en `parts` de cada movimiento
de `/confirm-upload` y **se validan todas antes de mover ningún saldo**. Si una
fila no cuadra, no se importa nada y el mensaje dice cuál.

---

## Qué no subir nunca

- **`.env`** — está ignorado, y contiene credenciales de base de datos, la
  clave de Gemini y `JWT_SECRET`.
- **`secrets/` y cualquier `.pem`** — la clave de Enable Banking lee tus cuentas.
- **`notion_update.py`** — ignorado a propósito: tiene un token en claro.
- Nada de credenciales en código, documentación ni ejemplos. Ya pasó dos veces:
  en `application.properties` y en el README.

Antes de commitear, comprueba qué entra. Un `git add -A` se llevó por delante
un fichero con un token y hubo que deshacerlo.

## Convenciones

- **Commits y comentarios de código**: catalán.
- **Documentación**: castellano, salvo `TESTING.md`, que está en catalán.
- **Interfaz**: en catalán, castellano, portugués o inglés, a elegir en
  Configuración. Cada texto es una clave de `frontend/public/lang/`
  (`Language_ca.properties`…, como en Liferay): **un texto nuevo va a los
  cuatro ficheros**, nunca escrito en la vista. Los mensajes del backend (errores
  y avisos de importación) también: van en
  `backend-java/src/main/resources/i18n/messages_xx.properties` y salen en el
  idioma de la cabecera `Accept-Language`. Ver `frontend/AGENTS.md` y
  `backend-java/AGENTS.md`.
- Los comentarios explican **por qué**, no qué. Especialmente si algo parece
  raro: casi siempre lo parece porque arregla un fallo concreto.
- **Los nombres dicen qué es cada cosa.** El código se tiene que entender
  leyéndolo sin los comentarios, así que nada de variables de una letra ni
  abreviaturas: `transaction` y no `t`, `category` y no `c` ni `cat`,
  `exception` o `error` y no `e`, `cancelButton` y no `cancelBtn`. Vale
  también para lambdas, parámetros de `catch` y bucles: `(first, second) ->` y
  no `(a, b) ->`. Si el nombre obvio ya está cogido en ese ámbito, busca otro
  que diga la diferencia (`candidate`, `stored`) en vez de acortarlo.
  `NamingConventionTest` (backend) y `contract.test.js` (frontend) fallan con
  cualquier variable de una sola letra, también en los tests, los scripts, el
  servidor del frontend y los alias de las consultas (`FROM Budget budget`, no
  `FROM Budget b`). Las abreviaturas no las detectan, así que ahí depende de
  quien escribe. La única excepción son los `.bat`: en `cmd` la variable de un
  `for` tiene que ser una letra (`%%f`).

## Trampas conocidas

- El backend escucha en el **8000**.
- **Los importes y las fechas no se formatean a mano**: `formatCurrency`,
  `formatDate`, `formatNumber` y `formatPercent` siguen el idioma (1.234,57 € en
  catalán, €1,234.57 en inglés). Un `toFixed(2)` o un `toLocaleDateString('ca-ES')`
  sale igual en todos los idiomas.
- **Una variable nueva del backend se añade también a `docker-compose.yml`.** En
  Docker el backend solo ve las que el compose le pasa; ponerla en el `.env` no
  basta. Pasó con `CORS_ALLOWED_ORIGINS` y con todas las opciones de sesión.
  `DockerComposeEnvironmentTest` falla si falta alguna.
- **Una migración nueva también cambia `init.sql`**, y al revés. Las dos tienen
  que llevar al mismo sitio: `MigrationsIntegrationTest` compara una base de
  datos nueva con una de agosto más todas las migraciones, y comprueba que cada
  migración se pueda pasar dos veces seguidas. Si una añade una restricción,
  que mire antes si ya existe (un `DO` con `pg_constraint`, como la 003).
- **El texto del backend no se pinta con `innerHTML` sin `escapeHtml`**, tampoco
  los mensajes de error: repiten lo que se les ha enviado. El servidor del
  frontend manda una Content-Security-Policy que solo permite scripts propios;
  un `<script>` inline o un `onclick=""` no funcionarían.
- PostgreSQL solo se publica en `127.0.0.1:5432`: se llega desde la propia
  máquina (DBeaver, copias), no desde la red. El backend no pasa por ahí, entra
  por `db:5432` dentro de Docker. No vuelvas a `"5432:5432"`.
- El `Dockerfile` usa `gradle assemble`, no `gradle build`: `build` arrastra
  `check`, que arrastra los tests de integración, y estos necesitan Docker.
- Los ficheros estáticos van con `Cache-Control: no-cache`. Sin eso el navegador
  se queda con el CSS y el JS viejos y parece que los cambios no se aplican.
- El **tema oscuro tiene tres piezas** (variables en `main.css`, variantes
  `dark:` y `css/dark.css`): ver `frontend/AGENTS.md`.
- El CI **no despliega**. Ejecuta los tests, la
  prueba de navegador, comprueba que las imágenes de Docker construyen y
  arrancan, y en `main` envía las dependencias de Gradle a GitHub para las
  alertas de Dependabot. Las acciones del CI las actualiza Dependabot una vez
  al mes (`.github/dependabot.yml`).

- **Producción** es `docker-compose.prod.yml` (ver `DESPLIEGUE.md`): Caddy sirve
  la web y lleva `/api` al backend en el mismo dominio, y es el único con puertos
  abiertos. Una variable nueva del backend va en **los dos** compose, y un cambio
  de la política de seguridad de `index.js`, también en `frontend/Caddyfile`; hay
  tests que lo comprueban.

## Más contexto

| Documento | Qué explica |
|---|---|
| [ARQUITECTURA.md](ARQUITECTURA.md) | Cómo funciona todo por dentro |
| [HISTORIAL.md](HISTORIAL.md) | Los fallos corregidos y por qué existen estas reglas |
| [AUTENTICACION.md](AUTENTICACION.md) | La sesión y sus límites |
| [BANCOS.md](BANCOS.md) | Conectar los bancos para que los movimientos lleguen solos |
| [MCP.md](MCP.md) | Consultar los gastos desde Claude Desktop |
| [LIFERAY.md](LIFERAY.md) | Preguntar al asistente desde otra web, como un widget de Liferay |
| [TESTING.md](TESTING.md) | Qué cubre cada test |
| [DESPLIEGUE.md](DESPLIEGUE.md) | Ponerla en un servidor con HTTPS, y las copias cifradas |
| [COPIAS_DE_SEGURIDAD.md](COPIAS_DE_SEGURIDAD.md) | Copias de la base de datos y cómo restaurarlas |
| [ACCESO_DESDE_EL_MOVIL.md](ACCESO_DESDE_EL_MOVIL.md) | Usar la aplicación desde el móvil con Tailscale |
