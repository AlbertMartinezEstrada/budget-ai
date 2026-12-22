# Desplegar en un servidor

La aplicación en internet, con HTTPS y un dominio propio. En casa no hace falta
nada de esto: ahí se usa `docker-compose.yml`, y desde el móvil
[Tailscale](ACCESO_DESDE_EL_MOVIL.md), que es más seguro porque no abre nada a
internet.

```
Internet ──443──▶ Caddy ──┬── ficheros de la web
                          └── /api ──▶ backend ──▶ base de datos
```

`docker-compose.prod.yml` solo publica los puertos de Caddy (80 y 443). Al
backend y a la base de datos no se llega desde fuera ni desde el propio
servidor.

## 1. Qué necesitas

- Un servidor con **Ubuntu 24.04**. Con 2 GB de memoria va bien; con 1 GB,
  compilar el backend puede quedarse sin memoria.
- Un **dominio** (o subdominio) con un registro `A` que apunte a la IP del
  servidor. Caddy lo necesita para pedir el certificado: hazlo antes de arrancar.

## 2. Preparar el servidor

Los proveedores entregan el servidor con el usuario `root`. Primero, uno tuyo
que entre con clave. En tu ordenador, si aún no tienes clave: `ssh-keygen -t ed25519`.
Después, dentro del servidor como root (cambia `albert` por el nombre que quieras):

```bash
adduser albert
usermod -aG sudo albert
rsync --archive --chown=albert:albert ~/.ssh /home/albert
```

Sal, entra con `ssh albert@IP-del-servidor` y comprueba que `sudo whoami`
responde `root`. Entonces:

```bash
git clone https://github.com/AlbertMartinezEstrada/budget-ai.git
cd budget-ai
sudo scripts/prepare-server.sh
```

El script deja SSH solo con clave (sin contraseñas y sin root), el cortafuegos
con SSH, 80 y 443, fail2ban, las actualizaciones de seguridad automáticas (si
una lo pide, reinicia a las 04:30) y Docker. Si no encuentra un usuario con
clave que pueda hacer `sudo`, se para sin tocar nada: si no, nadie podría volver
a entrar.

**No cierres esa sesión** hasta comprobar desde otro terminal que puedes entrar.
Y vuelve a entrar antes de seguir, para que tu usuario pueda usar Docker.

## 3. El `.env` del servidor

En la carpeta del proyecto. Es distinto del de casa, con contraseñas nuevas:

```bash
COMPOSE_FILE=docker-compose.prod.yml
APP_DOMAIN=<tu dominio, sin https://>

DB_NAME=budget
DB_USER=budget
DB_PASSWORD=<una cadena larga nueva>

AUTH_USERNAME=<tu usuario>
AUTH_PASSWORD=<una contraseña larga, distinta de la de casa>
JWT_SECRET=<una cadena larga nueva>

GEMINI_API_KEY=<opcional>
```

- Las cadenas largas, con `openssl rand -hex 32`, una para cada cosa.
- `COMPOSE_FILE` hace que `docker compose` y los scripts usen el fichero de
  producción sin decírselo cada vez.
- No hace falta poner `AUTH_SECURE_COOKIE` ni `CORS_ALLOWED_ORIGINS`: aquí la
  cookie siempre es `Secure` y el único origen es `https://APP_DOMAIN`.
- Que solo lo puedas leer tú: `chmod 600 .env`.

## 4. Arrancar

```bash
docker compose up -d --build
docker compose ps
```

La primera vez tarda unos minutos. Comprueba:

- `https://tu-dominio` abre con el candado, y `http://` lleva a `https://`.
- Después de entrar, en las herramientas del navegador (Aplicación → Cookies),
  `budget_session` sale marcada como `Secure`.

Si no hay certificado, `docker compose logs caddy` dice por qué. Casi siempre es
que el dominio aún no apunta al servidor.

## 5. Llevar tus datos

En casa, con Docker en marcha, haz una copia y súbela:

```bash
scripts/backup.sh
scp backups/budget_FECHA.sql albert@tu-dominio:
```

En el servidor, dentro de `budget-ai`:

```bash
scripts/restore.sh ~/budget_FECHA.sql
scripts/migrate.sh --estat
rm ~/budget_FECHA.sql
```

A partir de ahí usa solo una de las dos: lo que apuntes en casa no llega al
servidor, ni al revés.

## 6. Copias cifradas fuera del servidor

Una copia en el mismo servidor no sirve si se pierde el servidor.
`scripts/backup-remote.sh` hace la copia, la **cifra** y la sube a un almacén
externo con [restic](https://restic.net). Guarda las de los últimos 30 días y
una por mes durante un año.

Crea un *bucket* privado (Backblaze B2, Cloudflare R2 o S3) con una clave que
solo pueda tocar ese bucket, y un fichero `.env.backup` en la carpeta del
proyecto (git lo ignora) con `chmod 600`:

```bash
RESTIC_REPOSITORY="s3:https://<dirección S3 del proveedor>/<bucket>"
RESTIC_PASSWORD="<una cadena larga nueva>"
AWS_ACCESS_KEY_ID="<id de la clave>"
AWS_SECRET_ACCESS_KEY="<la clave>"
# Opcional: una dirección de healthchecks.io que te avisa si un día no hay copia.
BACKUP_PING_URL=""
```

**Guarda `RESTIC_PASSWORD` también en tu gestor de contraseñas.** Si solo está en
el servidor y el servidor se pierde, las copias no se pueden abrir.

```bash
scripts/backup-remote.sh --prepara    # crea el almacén, solo la primera vez
scripts/backup-remote.sh              # primera copia
scripts/backup-remote.sh --comprova   # la baja y la restaura en una base de datos aparte
```

`--comprova` no toca tus datos: enseña cuántos movimientos hay en la copia y
cuántos en la aplicación. Una copia que nunca se ha restaurado no se sabe si
sirve.

Y con `crontab -e`, cada noche una copia y cada mes una comprobación:

```
15 3 * * * $HOME/budget-ai/scripts/backup-remote.sh > /dev/null 2>&1
15 4 1 * * $HOME/budget-ai/scripts/backup-remote.sh --comprova > /dev/null 2>&1
```

Cada ejecución queda apuntada en `logs/backup.log`.

### Si se pierde el servidor

Repite los pasos 2, 3 y 4 en uno nuevo, vuelve a crear `.env.backup` y:

```bash
scripts/backup-remote.sh --baixa copia.sql
scripts/restore.sh copia.sql
rm copia.sql
```

## 7. Actualizar

```bash
git pull
docker compose up -d db
scripts/migrate.sh
docker compose up -d --build
```

`migrate.sh` hace una copia y aplica las migraciones que falten; si no hay
ninguna, no hace nada.
