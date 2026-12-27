# Budget AI - API Endpoints Documentation

## 📊 **Gestión de Transacciones**

### Transacciones existentes
- `GET /gastos` - Lista todas las transacciones
  - Query params: `categoryId`, `companyId` (filtros opcionales)
- `POST /upload-csv` - Sube un CSV del banco para clasificar
- `POST /confirm-upload` - Confirma y guarda transacciones revisadas

### Bancos conectados (`/bank-connections`)

- `GET /bank-connections` - `configurat` (si hay clave) y `connexions`, cada una con
  `id`, `banc`, `pais`, `valid_fins`, `caducada` y `comptes` (`id`, `nom`, `iban_final`,
  `moneda`, `account_id`, `des_de`, `actualitzat`, `error`, `per_revisar`).
  `error`: `LIMIT`, `EXPIRED`, `FAILED` o `null`
- `GET /bank-connections/banks?country=ES` - Bancos del país: `nom` y `proves` (en pruebas)
- `POST /bank-connections` - `{banc, pais}`. Devuelve la `url` donde autorizarlo y
  `web_del_banc` (si consta que los datos solo se escriben en la web del banco); también renueva
- `POST /bank-connections/finish` - `{code, state}` de la dirección de vuelta
- `PUT /bank-connections/accounts/{id}` - `{account_id, des_de}`. Un `account_id` negativo la
  desvincula; sin `des_de`, desde hoy. **409** si esa cuenta ya recibe otra
- `POST /bank-connections/accounts/{id}/sync` - Consulta ahora: `saved`, `per_revisar`, `message`.
  **409** si el banco no responde o no admite más consultas
- `GET /bank-connections/accounts/{id}/review` - `data`, con las mismas filas que `/upload-csv`,
  y `fins_a`. Se guardan con `/confirm-upload`
- `POST /bank-connections/accounts/{id}/reviewed` - `{fins_a}`. Lo no guardado hasta esa línea se
  descarta
- `DELETE /bank-connections/{id}` - Desconecta. Los movimientos guardados se quedan

### Categorías y Empresas
- `GET /categories` - Lista todas las categorías
- `GET /categories/{id}` - Obtiene una categoría
- `POST /categories` - Crea una categoría
- `PUT /categories/{id}` - Actualiza (parcial: un campo ausente no borra)
  - En las dos, **409** si el grupo que la recibe tiene movimientos o recurrentes;
    con `?moure_moviments=true` los pasa a la subcategoría
- `DELETE /categories/{id}` - Elimina. **409** si tiene movimientos, recurrentes o subcategorías
- `GET /companies` - Lista todas las empresas

Las categorías forman un árbol. Campos JSON:

| Campo | Qué es |
|---|---|
| `parent_id` | Grupo al que pertenece. `null` = primer nivel |
| `tipus_cost` | `FIXED` o `VARIABLE`. `null` en los grupos; en una hoja cuenta como variable |
| `es_fix` | Derivado, solo lectura |

**Las transacciones solo se asignan a hojas** (categorías sin hijos).
`POST /confirm-upload` rechaza un movimiento cuya categoría sea un grupo.

Para sacar una categoría de su grupo, envía `parent_id` negativo:

```json
PUT /categories/12
{"parent_id": -1}
```

---

## 💰 **Gestión de Cuentas** (`/accounts`)

- `GET /accounts` - Lista todas las cuentas
  - Query param: `activeOnly=true` para solo activas
- `GET /accounts/{id}` - Obtiene una cuenta específica
- `POST /accounts` - Crea una nueva cuenta
  ```json
  {
    "nom": "Cuenta Ahorro",
    "tipus": "AHORRO",
    "saldo_actual": 1000.00,
    "moneda": "EUR",
    "activa": true,
    "color": "#FF5722"
  }
  ```
- `PUT /accounts/{id}` - Actualiza una cuenta
- `DELETE /accounts/{id}` - Elimina una cuenta. **409** si tiene movimientos, es el
  otro lado de un traspaso o la usa un recurrente
- `POST /accounts/{id}/adjust-balance` - Ajusta el saldo manualmente
  ```json
  {
    "amount": 100.00,
    "operation": "ADD"  // o "SUBTRACT"
  }
  ```

**Tipos de cuenta:** `CORRIENTE`, `AHORRO`, `EFECTIVO`, `TARJETA`, `INVERSIONES`

---

## 📅 **Gestión de Presupuestos** (`/budgets`)

- `GET /budgets` - Lista todos los presupuestos
  - Query param: `activeOnly=true` para solo activos
- `GET /budgets/current` - Presupuestos activos en la fecha actual
  - Query param: `date` (opcional, formato: yyyy-MM-dd)
- `GET /budgets/monthly-summary` - **Resumen del mes por grupos y subcategorías**
  - Query params: `year`, `month` (opcionales; por defecto, el mes actual)
- `GET /budgets/monthly-income` - Sueldos ajustados por mes
- `PUT /budgets/monthly-income/{YYYY-MM}` - Fija el sueldo de un mes concreto
- `DELETE /budgets/monthly-income/{YYYY-MM}` - Vuelve al sueldo por defecto

Un presupuesto puede llevar `percentatge` (0-100) en vez de importe fijo: el
techo se calcula sobre el sueldo del mes. Enviar un `percentatge` negativo al
actualizar lo elimina. El sueldo por defecto es `expectedMonthlyIncome` en
`PUT /settings`.
- `GET /budgets/{id}` - Obtiene un presupuesto específico
- `POST /budgets` - Crea un nuevo presupuesto
  ```json
  {
    "category": {"id": 1},
    "quantitat_limit": 500.00,
    "periode_inici": "2026-03-01",
    "periode_fi": "2026-03-31",
    "actiu": true
  }
  ```
- `PUT /budgets/{id}` - Actualiza un presupuesto
- `DELETE /budgets/{id}` - Elimina un presupuesto

---

### Resumen mensual: coste de vida vs caja

`GET /budgets/monthly-summary?year=2026&month=3`

Devuelve el árbol de categorías con dos lecturas del mismo mes:

- **Coste de vida**: los gastos fijos entran prorrateados (600 €/año = 50 €/mes),
  caiga el cargo cuando caiga. Los variables, por su gasto real.
- **Caja**: lo que ha salido de la cuenta este mes, tal cual.

```json
[
  {
    "categoria": { "id": 1, "nom": "Coche", "parent_id": null, "tipus_cost": null },
    "es_grup": true,
    "quantitat_limit": 700.00,
    "cost_vida_pla": 130.00,
    "cost_vida_real": 95.00,
    "caixa_real": 645.00,
    "carrec_puntual_aquest_mes": true,
    "subcategories": [
      {
        "categoria": { "id": 2, "nom": "Seguro", "parent_id": 1, "tipus_cost": "FIXED" },
        "prorrateig_mensual": 50.00,
        "cost_vida_real": 50.00,
        "caixa_real": 600.00,
        "carrec_puntual_aquest_mes": true
      },
      {
        "categoria": { "id": 3, "nom": "Combustible", "parent_id": 1, "tipus_cost": "VARIABLE" },
        "prorrateig_mensual": 0,
        "cost_vida_real": 45.00,
        "cost_vida_pla": 80.00,
        "caixa_real": 45.00,
        "carrec_puntual_aquest_mes": false
      }
    ]
  }
]
```

`carrec_puntual_aquest_mes` avisa de que un fijo se ha cobrado este mes. Sin esa
marca, ver 645 € de caja cuando el coste de vida dice 95 € parece un error.

Un límite puesto directamente sobre un grupo manda sobre la suma de sus hijos.

En la sección `SAVINGS` («Estalvi i inversió») cada nodo trae además
`estalviat` (lo que ha pasado a una cuenta de ahorro o inversión, neto de lo que
ha vuelto; es también su `cost_vida_real`) y `gastat_del_fons` (lo pagado con esa
categoría que no es un traspaso). La sección comparte `base` y `restant` con la
de variables: se reparten el mismo bote.

---

## 🎯 **Gestión de Metas Financieras** (`/goals`)

- `GET /goals` - Lista todas las metas
  - Query param: `completed=false` para activas, `completed=true` para completadas
- `GET /goals/{id}` - Obtiene una meta específica
- `POST /goals` - Crea una nueva meta
  ```json
  {
    "nom": "Vacaciones en Italia",
    "descripcio": "Ahorrar para viaje de verano",
    "quantitat_objectiu": 3000.00,
    "quantitat_actual": 500.00,
    "data_objectiu": "2026-07-01",
    "account": {"id": 2}
  }
  ```
- `PUT /goals/{id}` - Actualiza una meta (solo lo que llega). `treure_data_objectiu:
  true` quita la fecha, y `completat` se recalcula
- `POST /goals/{id}/add-amount` - Añade dinero a una meta
  ```json
  {
    "amount": 100.00
  }
  ```
- `DELETE /goals/{id}` - Elimina una meta

---

## 🔄 **Gestión de Transacciones Recurrentes** (`/recurring`)

- `GET /recurring` - Lista todas las transacciones recurrentes
  - Query param: `activeOnly=true` para solo activas
- `GET /recurring/{id}` - Obtiene una transacción recurrente específica
- `POST /recurring` - Crea una nueva transacción recurrente
  ```json
  {
    "nom": "Suscripción Netflix",
    "category": {"id": 9},
    "company": {"id": 15},
    "import": 12.99,
    "tipus": "EXPENSE",
    "frequencia": "MENSUAL",
    "proxima_data": "2026-04-01",
    "account": {"id": 1},
    "activa": true,
    "descripcio": "Suscripción mensual"
  }
  ```
- `PUT /recurring/{id}` - Actualiza una transacción recurrente
  - Si ya contaba en meses anteriores, estos no cambian: devuelve una versión
    nueva, con otro `id`, vigente desde este mes
- `DELETE /recurring/{id}` - La cierra; si es de este mes, la elimina
  - `account: {"id": -1}` quita la cuenta; si no se envía, se conserva
- `POST /recurring/process` - Crea los movimientos vencidos, todos los periodos de
  una vez, y mueve el saldo. Solo de los recurrentes con cuenta
  ```json
  {"message": "…", "creats": 3, "sense_compte": ["Alquiler"]}
  ```

**Frecuencias:** `DIARIA`, `SETMANAL`, `MENSUAL`, `TRIMESTRAL`, `ANUAL`

---

## 🔁 **Gestión de Transferencias** (`/transfers`)

- `GET /transfers` - Lista todas las transferencias
  - Query param: `accountId` para filtrar por cuenta
- `GET /transfers/{id}` - Obtiene una transferencia específica
- `POST /transfers` - Crea una nueva transferencia entre cuentas. La pantalla ya no
  lo usa: crea un traspaso con `POST /gastos` y `compte_contrapart_id`
  ```json
  {
    "sourceAccount": {"id": 1},
    "destinationAccount": {"id": 2},
    "import": 500.00,
    "data": "2026-02-27",
    "descripcio": "Ahorro mensual"
  }
  ```
- `DELETE /transfers/{id}` - Elimina una transferencia

---

## ⇄ **Traspasos sin marcar** (`/traspassos`)

Un traspaso entre cuentas propias es un movimiento con `compte_contrapart_id`:
solo mueve los saldos y no cuenta en el análisis. Si las dos patas se guardaron
como movimientos normales (un gasto en una cuenta y un ingreso en otra), cuentan
dos veces hasta que se juntan.

- `GET /traspassos/sense-marcar` - Pares que parecen traspasos: gasto e ingreso
  del mismo importe en cuentas distintas, a ±3 días
  ```json
  [{"sortida": {"id": 2, "data": "2026-10-06", "compte": "Compte Principal", "compte_id": 1,
                "descripcio": "TRANSFERENCIA A TRADE REPUBLIC", "categoria": "Estalvis"},
    "entrada": {"id": 3, "data": "2026-10-06", "compte": "Trade Republic", "compte_id": 3,
                "descripcio": "Incoming transfer from …", "categoria": "Altres"},
    "import": 1276.00}]
  ```
- `POST /traspassos/ajuntar` - Los junta: la salida pasa a ser el traspaso y la
  entrada se borra. Los saldos no cambian. 400 si no son un gasto y un ingreso
  del mismo importe en cuentas distintas.
  ```json
  {"sortida_id": 2, "entrada_id": 3}
  ```

Al marcar un traspaso con `POST`/`PUT /gastos` o al confirmar una importación,
la otra pata sin marcar se junta sola.

---

## ≈ **Posibles repetidos** (`/gastos/possibles-repetits`)

- `GET /gastos/possibles-repetits` - Pares de movimientos de la misma cuenta que
  podrían ser el mismo guardado dos veces, los más recientes primero. Solo los
  propone; el que sobra se borra con `DELETE /gastos/{id}`.
  ```json
  [{"compte": "Compte Principal", "type": "EXPENSE", "import": 32.50,
    "moviments": [
      {"id": 7, "data": "2026-10-02", "descripcio": "Ca la Maria", "categoria": "Altres",
       "manual": true, "dividit": false, "deute": false},
      {"id": 9, "data": "2026-10-03", "descripcio": "TPV 0231 RESTAURACIO", "categoria": "Altres",
       "manual": false, "dividit": false, "deute": false}]}]
  ```

En la revisión de `POST /upload-csv`, una línea que se parece a un movimiento ya
guardado trae `possible_repetit` (`null` si no): `{"id", "data", "descripcio",
"manual"}`. No se guarda ni se lee al confirmar.

---

## 🤝 **Deudas y préstamos** (`/debts`)

Lo devuelto no se guarda: sale de los movimientos con `deute_id`. Cada deuda
llega con `retornat`, `descomptat`, `pendent`, `endarrerit`, `proper_pagament`,
`calendari` (los recibos) y `moviments`.

- `GET /debts` - Lista las deudas, las abiertas primero
- `GET /debts/{id}` - Una deuda
- `POST /debts` - Crea una deuda
  ```json
  {
    "nom": "Steam Deck",
    "direccio": "DEC",
    "import": 779.00,
    "data": "2026-09-01",
    "forma_retorn": "QUOTES",
    "quota": 97.38,
    "frequencia": "MENSUAL",
    "data_primer_pagament": "2026-09-08",
    "category": {"id": 41}
  }
  ```
- `PUT /debts/{id}` - Actualización parcial
- `DELETE /debts/{id}` - Borra la deuda; los movimientos se quedan, sin vínculo.
  Con `?tornar_a_comptar=true` vuelven a contar en el presupuesto
- `GET /gastos/{id}/deutes-oberts` - Las deudas que abrió un pago compartido
- `DELETE /gastos/{id}?desfer_deutes=true` y `PUT /gastos/{id}/parts?desfer_deutes=true` -
  Las quitan también
- `POST /debts/{id}/rebuts-eliminats` - Quita un recibo del calendario
  ```json
  {"data": "2026-09-08", "descomptar": false}
  ```
  Con `descomptar: false` se salta (el plan se alarga un recibo); con `true`, su
  importe se resta de la deuda. 400 si algún pago eligió ese recibo.
- `DELETE /debts/{id}/rebuts-eliminats/{data}` - Lo vuelve a poner
- `POST /debts/{id}/saldat-a-ma` - La marca como pagada a mano, sin movimiento
  (cuerpo opcional `{"data": "2026-12-12"}`; sin él, hoy). `pendent` pasa a 0 y
  `pagat_a_ma` dice cuánto faltaba. 400 si ya está saldada o ya estaba marcada.
- `DELETE /debts/{id}/saldat-a-ma` - Lo deshace. 400 si no estaba marcada.

Cada deuda lleva `persona` (`{"id": 3, "nom": "Joan"}` o `null`). En `POST` y
`PUT` se puede mandar `{"nom": "Joan"}` (la busca sin distinguir mayúsculas o la
crea) o `{"id": 3}`; en `PUT`, `{"id": -1}` la quita. `saldat_a_ma` y
`pagat_a_ma` son solo de lectura.

### Personas

- `GET /persones` - Todas, por orden alfabético: `[{"id": 3, "nom": "Joan"}]`
- `POST /persones` - Crea una (`{"nom": "Joan"}`); si ya existe, devuelve esa.
  400 si el nombre está vacío o pasa de 150 caracteres.

Cada recibo de `calendari`: `data`, `import`, `pagat`, `eliminable` y `estat`
(`PAGAT`, `PARCIAL`, `TOCA` —el del mes en curso, sin pagar—, `PENDENT`,
`ENDARRERIT` —su mes ya acabó—, `SALTAT` o `DESCOMPTAT`). Un movimiento elige el
recibo que paga con `deute_rebut` en `POST`/`PUT /gastos`; sin él, paga el
primero sin pagar.

### Gastos compartidos

- `POST /despeses-compartides` - Comparte un pago ya guardado y le vincula los
  Bizums que lo devuelven. Divide el pago en mi parte (cuenta) y una parte por
  persona (no cuentan), crea una deuda `EM_DEUEN` por persona y excluye y vincula
  los Bizums de cada una a la suya. Devuelve la lista de deudas.
  ```json
  {"moviment_id": 120, "nom": "Cena", "deutors": [
    {"persona": {"nom": "Joan"}, "import": 15.00, "cobraments": [121]},
    {"persona": {"id": 4}, "import": 25.00, "cobraments": []}
  ]}
  ```
  Mi parte es el importe menos lo que deben (puede ser 0); `nom` vacío toma la
  empresa del pago; `cobraments` puede ir vacío si los Bizums no han llegado.
  400 si el pago ya está dividido, tiene deuda o es un traspaso, si una persona
  sale dos veces o sin nombre, si lo que deben pasa del importe o si los Bizums
  de alguien suman más de lo que debe. La forma de antes
  (`{"moviment_id", "part_meva", "nom", "cobraments"}`) sigue valiendo y crea una
  sola deuda sin persona.

Al importar, en `POST /confirm-upload` el pago lleva
`"despesa_compartida": {"clau": "fila-3", "nom": "Cena", "deutors": [{"persona": {"nom": "Joan"}, "import": 15.00}]}`
y cada Bizum `"cobrament_de": "fila-3"` y `"cobrament_deutor": 0` (la posición
de quien lo envía en `deutors`). Son solo de entrada: no se devuelven.

---

## 📈 **Analytics y Reportes** (`/analytics`)

### Resumen Mensual
- `GET /analytics/monthly-summary` - Resumen del mes actual
  - Query params: `year`, `month` (opcionales)
  ```json
  {
    "period": "2026-02",
    "total_income": 2500.00,
    "total_expense": 1800.00,
    "total_savings": 500.00,
    "spent_from_savings": 0.00,
    "savings_rate": 20.00,
    "balance": 700.00,
    "unassigned": 200.00,
    "transaction_count": 45
  }
  ```
  Con el mismo criterio que el presupuesto (`MoneyFlows`): ni los traspasos entre
  cuentas del día a día ni lo marcado como «no comptar» son ingreso o gasto.
  `total_savings` es lo que ha ido a las categorías de Estalvi i inversió, esté
  marcado como traspaso o no, menos lo que ha vuelto; `savings_rate`, su % de
  los ingresos (`null` sin ingresos). `spent_from_savings` es la parte de
  `total_expense` pagada desde una cuenta de ahorro, y `unassigned` lo que queda
  sin destinar: ingresos menos gastos y ahorro, sin restar esa parte.

### Resumen de todo (tablero)
- `GET /analytics/overall` - Las mismas claves que el resumen mensual, sin
  `period`, de todos los movimientos, y `top_categories`: las cinco categorías
  con más gasto, como en el desglose.

### La pestaña General
- `GET /analytics/general` - Un periodo con contexto
  - Query params: `from`, `to` (`AAAA-MM`, opcionales). Sin `to`, el mes actual;
    sin `from`, solo `to`. Como mucho 36 meses, y nunca más allá del mes actual.
  ```json
  {
    "des_de": "2026-07", "fins_a": "2026-09", "mesos": 3,
    "resum": { "total_income": 6000.00, "total_expense": 4326.59, "total_savings": 750.00,
               "spent_from_savings": 0, "savings_rate": 12.50, "balance": 1673.41,
               "unassigned": 923.41, "transaction_count": 61 },
    "anterior": { "des_de": "2026-04", "fins_a": "2026-06", "...": "las mismas claves" },
    "habitual": { "mesos_base": 2, "total_income": 6000.00, "total_expense": 3347.49,
                  "total_savings": 900.00, "unassigned": 1752.51 },
    "estructura": [{ "periode": "2026-07", "ingressos": 2000.00, "fixos": 1153.33,
                     "variables": 625.00, "estalvi": 200.00, "gastat_del_fons": 0,
                     "sense_destinar": 21.67 }],
    "evolucio": [{ "period": "2025-10", "...": "las claves del resumen" }],
    "categories": [{ "categoria_id": 4, "nom": "Gast mensual", "seccio": "VARIABLE",
                     "total": 2066.60, "percentatge": 47.8, "moviments": 30,
                     "subcategories": [] }],
    "sense_classificar": { "total": 45.00, "moviments": 1, "percentatge": 1.0 },
    "comercos": { "per_import": [{ "nom": "Lloguer", "total": 1659.99, "moviments": 3 }],
                  "per_visites": [{ "nom": "Cafeteria Sol", "total": 19.20, "moviments": 8 }] },
    "despesa_formiga": { "llindar": 10.00, "total": 39.60, "moviments": 14, "percentatge": 0.9,
                         "comercos": [{ "nom": "Cafeteria Sol", "total": 19.20, "moviments": 8 }] }
  }
  ```
  `habitual` es la media mensual de los seis meses de antes con movimientos, por
  el largo del periodo (`null` si no hay ninguno). `evolucio`, los 12 meses hasta
  `fins_a`. En `categories`, lo que no tiene categoría va en un bloque sin id
  («Sin categoría»). `sense_classificar` suma lo que no tiene categoría y lo que
  está en «Altres».
- `GET /analytics/category-movements` - Las líneas de gasto de una categoría (y
  de todo lo que cuelga de ella) en un periodo, de la más nueva a la más vieja
  - Query params: `categoryId` (sin él, las que no tienen categoría), `from`, `to`
  ```json
  [{ "transaccio_id": 12, "data": "2026-09-12", "empresa": "Cafeteria Sol",
     "descripcio": "CAFETERIA SOL", "categoria": "Bars i restaurants",
     "import": 2.40, "es_part": false }]
  ```

### La pestaña Decisiones
- `GET /analytics/decisions` - Recurrentes al año, lo que sube y los datos del
  simulador
  ```json
  {
    "periode": "2026-10", "mes_desti": "2026-11",
    "mesos_mostra": ["2026-09", "2026-08", "2026-07"],
    "recurrents": {
      "total_anual": 8031.72, "total_mensual": 669.31,
      "partides": [{ "id": 3, "nom": "Netflix", "categoria": "Netflix", "bloc": "Subscripcions",
                     "frequencia": "MENSUAL", "import": 12.99, "mensual": 12.99, "anual": 155.88,
                     "proxima_data": "2026-11-01" }]
    },
    "tendencies": [{ "categoria_id": 12, "nom": "Compres i roba", "bloc": "Gast mensual",
                     "mesos": [{ "periode": "2026-05", "real": 30.00 }],
                     "abans": 31.00, "ultim": 85.00, "increment": 54.00, "increment_percent": 174 }],
    "simulador": {
      "estalvi_mensual": 250.00, "ingressos_mensuals": 2000.00, "estalvi_pla": 300.00,
      "partides": [{ "categoria_id": 7, "nom": "Delivery", "bloc": "Gast mensual", "pla": 60.00,
                     "mitjana_real": 90.00, "te_pla_propi": true, "percentatge": null, "base": 1446.67 }]
    },
    "metes": [{ "id": 1, "nom": "Viatge", "objectiu": 3000.00, "actual": 1200.00,
                "falta": 1800.00, "data_objectiu": "2027-04-30" }]
  }
  ```
  `mesos_mostra`: los meses cerrados con movimientos de los que salen las medias
  (hasta tres). `estalvi_mensual` e `ingressos_mensuals` son `null` sin ninguno.
  Una tendencia es una subcategoría variable que ha subido los tres últimos
  meses cerrados y cuyo último mes está al menos un 20 % y 10 € por encima de
  la media anterior (`abans`). `percentatge` y `base` sirven para aplicar un
  cambio a un plan por porcentaje sin convertirlo en importe.

### Plan frente a real
- `GET /analytics/budget-vs-actual` - El plan del presupuesto frente a lo que
  ha pasado de verdad, mes a mes
  - Query params: `from`, `to` (`AAAA-MM`, opcionales). Sin `to`, hasta el mes
    actual; sin `from`, los seis meses hasta `to`. Como mucho 24 meses, y nunca
    más allá del mes actual. Un mes mal escrito o un rango al revés dan 400.
  ```json
  {
    "des_de": "2026-05",
    "fins_a": "2026-10",
    "mesos": [{
      "periode": "2026-10", "mes_en_curs": true, "te_pla": true,
      "seccions": [{
        "tipus": "VARIABLE", "pla": 540.00, "real": 675.00, "desviacio": 135.00,
        "desviacio_percent": 25.0, "estat": "DESVIAT",
        "blocs": [{ "categoria_id": 4, "nom": "Gast mensual", "es_grup": true,
                    "pla": 540.00, "real": 675.00, "desviacio": 135.00,
                    "desviacio_percent": 25.0, "estat": "DESVIAT",
                    "carrec_irregular": false, "subcategories": [] }]
      }]
    }],
    "blocs": [{
      "categoria_id": 4, "nom": "Gast mensual", "seccio": "VARIABLE",
      "mesos": [{ "periode": "2026-05", "pla": 540.00, "real": 500.00, "desviacio": -40.00, "estat": "BE" }],
      "mesos_tancats_amb_pla": 5, "mesos_be": 1, "mesos_avis": 1, "mesos_desviats": 3,
      "mesos_puntuals": 0, "pla_total": 2700.00, "real_total": 3010.00,
      "desviacio_mitjana": 62.00, "estat_acumulat": "DESVIAT"
    }]
  }
  ```
  `real` es lo que ha pasado de verdad (lo gastado, lo apartado o lo cobrado) y
  `desviacio`, real menos plan. `estat`: `BE`, `AVIS` (fuera por poco, hasta el
  10 % o 5 €), `DESVIAT`, `SENSE_PLA`, `CARREC_PUNTUAL` (recurrente trimestral o
  anual) o `EN_CURS` (ahorro o ingreso que aún puede llegar este mes). En gastos
  lo malo es pasarse; en ahorro e ingresos, quedarse corto. El resumen de cada
  bloque solo cuenta los meses cerrados con plan.

### Previsión y propuestas
- `GET /analytics/budget-advice` - Cómo acabará el mes en curso (gastos
  variables) y qué cambiar del plan el mes que viene
  ```json
  {
    "periode": "2026-10", "dia": 13, "dies_mes": 31,
    "previsio": [{ "categoria_id": 4, "nom": "Gast mensual", "es_grup": true,
                   "pla": 600.00, "real": 290.00, "previsio": 673.61,
                   "base_previsio": "HISTORIC", "estat_previst": "DESVIAT",
                   "disponible_per_dia": 16.32, "subcategories": [] }],
    "mes_desti": "2026-11",
    "mesos_mostra": ["2026-09", "2026-08", "2026-07"],
    "recomanacions": [{ "categoria_id": 7, "nom": "Bars i restaurants", "es_grup": false,
                        "tipus": "PUJAR", "pla_actual": 100.00, "proposta": 135.00,
                        "diferencia": 35.00, "mitjana_real": 135.00, "maxim_real": 160.00,
                        "mesos_passats": 3,
                        "mesos": [{ "periode": "2026-09", "real": 140.00 }],
                        "percentatge_actual": null, "percentatge_proposat": null }],
    "efecte_net": 70.00
  }
  ```
  `previsio` es lo gastado hasta hoy más lo que se suele gastar en los días que
  quedan (`base_previsio`: `HISTORIC`, la media de los últimos meses; `PLA`,
  sin meses anteriores; `RITME`, sin plan tampoco). `disponible_per_dia`, lo que
  queda del plan entre los días que faltan, hoy incluido. `tipus`: `PUJAR` o
  `BAIXAR`. Un plan por porcentaje trae también `percentatge_proposat`, sobre la
  base de este mes.

### Aplicar cambios de plan
- `POST /budgets/apply-changes` - Copia el plan del mes anterior al mes
  indicado (sin tocar lo que ya tenga) y pone los cambios encima, todo o nada
  ```json
  { "periode": "2026-11",
    "canvis": [{ "categoria_id": 7, "import": 135.00 },
               { "categoria_id": 8, "percentatge": 12.5 }] }
  ```
  Respuesta: `{ "periode", "copiats", "aplicats", "omesos" }`. Cada cambio lleva
  un importe o un porcentaje, nunca los dos (400). Una categoría que no existe
  da 404. Una con un presupuesto de más de un mes no se toca y sale en `omesos`.

### Desglose por Categorías
- `GET /analytics/category-breakdown` - Gastos por categoría del mes
  - Query params: `year`, `month` (opcionales)
  ```json
  [
    {
      "category": "Menjar i supermercat",
      "total": 450.00,
      "percentage": 25.0
    }
  ]
  ```

### Resumen Anual
- `GET /analytics/yearly-summary` - Resumen del año
  - Query param: `year` (opcional)
  ```json
  {
    "year": 2026,
    "total_income": 30000.00,
    "total_expense": 21600.00,
    "total_savings": 6000.00,
    "savings_rate": 20.00,
    "balance": 8400.00,
    "average_monthly_expense": 1800.00,
    "average_monthly_income": 2500.00
  }
  ```

### Tendencia Mensual
- `GET /analytics/monthly-trend` - Evolución mes a mes del año
  - Query param: `year` (opcional)

---

## 🤖 **Asistente** (Spring AI con Gemini)

- `GET /ia/prova` - Comprueba que el modelo de chat responde
  ```json
  {"resposta": "funciona"}
  ```
  Sin `GEMINI_API_KEY`, **503** con el mensaje de que falta la clave (en el
  idioma de `Accept-Language`). Si Gemini no contesta o rechaza la clave, **502**:
  el motivo está en el log del backend.
- `POST /asistente` - Contesta una pregunta sobre los gastos, en el idioma de
  `Accept-Language`. Solo consulta. Además de la sesión, acepta
  `Authorization: Bearer <ASSISTANT_TOKEN>`. Ver [LIFERAY.md](../LIFERAY.md).
  ```json
  {"pregunta": "¿Cuánto gasté en restaurantes en septiembre?"}
  ```
  ```json
  {"resposta": "En septiembre gastaste 84,30 € en restaurantes."}
  ```
  Una pregunta vacía o de más de 500 caracteres es un **400**. Sin clave o sin
  respuesta de Gemini, como `/ia/prova`.

- `GET /gastos/cerca?text=cena con amigos` - Los 10 movimientos más parecidos por
  significado, de más a menos
  ```json
  [{"similitud": 0.78, "moviment": {"id": 12, "empresa": "Restaurante La Tasca", "cost": 42.50}}]
  ```
  `moviment` es el movimiento entero, como en `GET /gastos`. Un texto vacío o de
  más de 200 caracteres es un **400**. Sin clave, 503; si Gemini falla, 502.

- `POST /asistente/propostes` - Propone una categoría para los movimientos que no
  tienen. **No guarda nada**: `[{"moviment": {…}, "categoria": "Transport", "motiu": "…"}]`.
  503 sin clave, 502 si Gemini falla
- `POST /asistente/propostes/confirmar` - Guarda las aprobadas:
  `[{"id": 12, "categoria": "Transport"}]` → `{"aplicades": 1, "omeses": 0}`. Omite
  los movimientos que ya tienen categoría; con una categoría que no existe o es un
  grupo, **400** y no guarda ninguna
- `GET /documents` - Los documentos a los que se puede preguntar: `[{"nom": "contrato.pdf", "pagines": 3}]`
- `POST /documents` - Sube un PDF (multipart, campo `file`, máximo 10 MB y 200
  páginas). Uno con el mismo nombre se sustituye. Un fichero que no es un PDF, con
  contraseña o escaneado es un **400**.
- `DELETE /documents?nom=contrato.pdf` - **204**, o 404 si no existe
- `POST /documents/pregunta` - Responde con lo que dicen los documentos
  ```json
  {"pregunta": "¿Qué dice el contrato sobre la baja?"}
  ```
  ```json
  {"resposta": "Hay que avisar 15 días antes.", "fonts": [{"document": "contrato.pdf", "pagina": 2}]}
  ```
  Si los documentos no lo dicen, la respuesta lo dice y `fonts` va vacío.

- `POST /mcp` - Servidor MCP (Streamable HTTP) con tres herramientas de lectura. No
  usa la sesión sino `Authorization: Bearer <MCP_TOKEN>`. Ver [MCP.md](../MCP.md).

---

## 🎨 **Frontend Integration Notes**

1. **Colores para cuentas**: Usar formato hex (#FF5722)
2. **Fechas**: Formato ISO 8601 (yyyy-MM-dd)
3. **Montos**: Siempre en formato decimal (1234.56)
4. **CORS**: Habilitado para todos los orígenes

## 🔐 **Base de Datos**

Al iniciar con Docker, se crean automáticamente:
- Categorías predefinidas (20 categorías)
- Cuenta principal por defecto ("Compte Principal")
- Todas las tablas necesarias con constraints y FKs

## 🚀 **Próximas Funcionalidades Sugeridas**

- [ ] Dashboard con gráficos
- [ ] Alertas cuando se excede un presupuesto
- [ ] Exportación de reportes a PDF/Excel
- [ ] Soporte multi-usuario con autenticación
- [ ] App móvil
