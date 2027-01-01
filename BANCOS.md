# Conectar los bancos

Con esto, los movimientos llegan solos: no hace falta bajar el extracto ni
subirlo. Los bancos no dan acceso directo a un particular, así que se pasa por
[Enable Banking](https://enablebanking.com), un servicio autorizado que es
gratuito para conectar tus propias cuentas. El permiso que se pide es **solo para
leer** cuentas y movimientos, y esta aplicación nunca te pide la contraseña del
banco.

## Dónde escribes la contraseña

**Depende del banco, y no siempre está garantizado que sea en su web.** Enable
Banking admite tres maneras: que el banco te lleve a su propia web (*redirect*), que
confirmes en su app (*decoupled*) o que escribas los datos en una página de Enable
Banking (*embedded*).

Antes de salir hacia el banco, la aplicación pregunta a Enable Banking cuál usa y te
lo dice. Si no lo confirma, te avisa en rojo. En cualquier caso, **mira la barra de
direcciones antes de escribir nada**: si no es la web de tu banco, cierra la página
y sigue con el CSV. Haz lo mismo al enlazar las cuentas en el panel de Enable
Banking.

Enable Banking dice que en
[España](https://enablebanking.com/docs/markets/es/) (nombra a CaixaBank, el grupo
de imagin) y en [Portugal](https://enablebanking.com/docs/markets/pt/) (nombra a
Millennium BCP, el grupo de ActivoBank) lo habitual es *redirect*. De imagin,
ActivoBank, Revolut y Trade Republic en concreto no lo hemos podido confirmar.

Los movimientos pasan por los servidores de Enable Banking. Si no quieres eso,
la importación de extractos en CSV sigue igual que siempre.

## Qué bancos

| Banco | Cómo |
|---|---|
| imagin | Conectado. Si la autorización falla en el ordenador, abre el enlace en el móvil |
| Revolut | Conectado |
| ActivoBank (Portugal) | Conectado. Un pago con tarjeta puede llegar dos veces, con textos distintos: el segundo se queda para revisar |
| Trade Republic | Conectado, si ahí solo entra y sale dinero tuyo. Llegan la fecha, el importe y el sentido, **sin concepto**: lo que no sea un traspaso reconocido habrá que revisarlo a mano. Si pagas o inviertes desde ahí, mejor el CSV |

Es lo que cuentan otros proyectos que usan el mismo servicio; no está probado
con cuentas reales desde aquí.

## Una sola vez: la clave

1. Crea una cuenta en [enablebanking.com](https://enablebanking.com) y entra en
   el panel, en **API applications**.
2. Da de alta una aplicación nueva:
   - Entorno: **Production**.
   - Clave: deja que la genere el navegador. Al guardar se descarga un fichero
     `.pem`. Es la única copia.
   - Nombre: el que quieras, por ejemplo `Budget AI`.
   - **Redirect URL**: `https://localhost:3000/`, con la barra del final.
   - Si pide enlaces de privacidad y condiciones, son para aplicaciones con más
     usuarios: sirve cualquier dirección tuya.
3. En el mismo panel, activa la aplicación con **Activate by linking accounts**
   y enlaza las cuentas de tus bancos. Es el modo gratuito: la aplicación solo
   podrá ver las cuentas que enlaces aquí.
4. Copia el `.pem` en la carpeta `secrets/` del proyecto, **sin cambiarle el
   nombre**: el nombre es el identificador de la aplicación.
5. Aplica la migración y reconstruye:

```bash
scripts/migrate.sh
docker compose up -d --build
```

La clave no se sube nunca a GitHub: `.gitignore` excluye `secrets/` y cualquier
`.pem`. Si se te escapa, borra la aplicación en Enable Banking y crea otra.

## Cada banco

En **Importar CSV**, arriba del todo:

1. **Conectar un banco**, elige el país y el banco, y **Autorizar el acceso**.
2. Mira el aviso sobre dónde se escriben los datos y autoriza el acceso. Al acabar, el navegador va a una dirección
   que empieza por `https://localhost:3000/?…` y **dice que no se puede abrir**.
   Es normal: en casa la aplicación no tiene `https`.
3. Copia la dirección entera de la barra, pégala en la aplicación y pulsa
   **Terminar la conexión**. El código caduca en unos minutos.
4. Di a qué cuenta de la aplicación va y **desde qué día**. Pon el día siguiente
   al último movimiento que ya tengas: el saldo de la cuenta cambia con cada
   movimiento nuevo.

En un servidor con HTTPS ([DESPLIEGUE.md](DESPLIEGUE.md)) no hay que pegar nada:
la Redirect URL es `https://tu-dominio/` y la aplicación termina sola.

### Antes de conectar: los traspasos

Pasar dinero de imagin a Trade Republic no es un gasto, pero el banco no lo dice.
En **Importar CSV → Reglas de importación**, crea una regla por cada cuenta tuya a
la que envías dinero: el texto que pone tu banco y la cuenta a la que va. Así el
traspaso mueve las dos cuentas, y cuando llega la otra mitad se reconoce sola y no
hay que revisarla.

**Lo que inviertes en Revolut** sale de la cuenta normal hacia la de inversión.
Crea en Cuentas una de tipo Inversiones (por ejemplo, «Revolut Inversión») y una
regla con el texto que pone Revolut. Entonces cuenta como ahorro e inversión y no
como gasto. El texto exacto se ve en los primeros movimientos que lleguen; si alguno
ya se ha guardado como gasto, edítalo y ponle la cuenta del traspaso.

## Qué pasa después

Cada cuenta se consulta sola cada ocho horas, mientras la aplicación esté
encendida, y con **Actualizar ahora** cuando quieras. Los bancos admiten unas
cuatro consultas al día.

Lo que está claro se guarda solo. Lo demás espera en **Revisar**, con la misma
tabla que un extracto, y el Panel lo avisa:

- lo que se parece a un movimiento que ya tienes (mismo importe, ±3 días y otro texto);
- lo que viene sin concepto o en otra moneda;
- lo que la IA no sabe clasificar con seguridad. Cuando pones o corriges la
  categoría de un comercio, la app la recuerda y la próxima vez no pregunta, salvo
  que a ese comercio le pongas unas veces una y otras otra.

Lo que dejes desmarcado al revisar no se vuelve a proponer. Lo que se ha
guardado se puede editar o borrar en Movimientos, y si lo borras no vuelve.

**El permiso caduca** a los 180 días como mucho; algunos bancos dan menos. El
Panel avisa, y **Renovar el permiso** repite los pasos de conectar sin perder
nada.

## Si algo falla

| Qué dice | Qué hacer |
|---|---|
| Hace falta una clave gratuita | No hay ningún `.pem` en `secrets/`, o falta reconstruir el backend |
| El banco no devuelve ninguna cuenta | Enlaza la cuenta en el panel de Enable Banking (paso 3 de la clave) |
| Error de *redirect* al continuar | La Redirect URL del panel tiene que ser idéntica a `ENABLE_BANKING_REDIRECT_URL` |
| No admite más consultas hoy | Se ha llegado al límite del banco: se vuelve a probar solo |

Variables opcionales del `.env`: `ENABLE_BANKING_APP_ID`, si el `.pem` tiene
otro nombre o hay más de uno, y `ENABLE_BANKING_REDIRECT_URL`.
