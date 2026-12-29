#!/bin/bash
# Use only in an empty build directory containing fnpack's coladic Docker template.
set -eu
: "${COLA_HOME:?private catalog directory}" "${COLA_HTTPS:?fnOS HTTPS origin}" "${COLA_OWNER:?NAS owner UID}"
test -d coladic/app/docker
test -d "$COLA_HOME/dic-console"
test "$(id -u)" = "$COLA_OWNER"
case "$COLA_HOME" in *[!a-zA-Z0-9_./-]*) exit 1;; esac
case "$COLA_HTTPS" in *[!a-zA-Z0-9:./-]*) exit 1;; esac
cp source/fnos_viewer/{gateway.py,index.html,style.css,viewer.js} coladic/app/
cd coladic
cat > manifest <<'EOF'
appname               = coladic
version               = 1.0.1
display_name          = Cola DIC 登录
desc                  = 在飞牛网页中登录 DIC Music，供本机 Cola Music 使用。仅限机主。
platform              = x86
os_min_version        = 1.2.0401
source                = thirdparty
maintainer            = Cola Music
distributor           = Cola Music
desktop_uidir         = ui
desktop_applaunchname = coladic.Application
checkport             = false
EOF
cat > app/ui/config <<'EOF'
{".url":{"coladic.Application":{
  "title":"Cola DIC 登录","icon":"images/icon_{0}.png","type":"url","protocol":"",
  "gatewayPrefix":"/app/coladic","gatewaySocket":"app.sock","url":"/app/coladic/",
  "allUsers":false,"control":{"accessPerm":"readonly"}
}}}
EOF
cat > config/resource <<'EOF'
{"docker-project":{"projects":[{"name":"coladic","path":"docker"}]}}
EOF
cat > app/docker/docker-compose.yaml <<EOF
services:
  gateway:
    image: cola-dic-browser:1
    pull_policy: never
    container_name: cola-dic-web
    network_mode: none
    restart: unless-stopped
    read_only: true
    pids_limit: 24
    mem_limit: 96m
    user: "0:0"
    cap_drop: [ALL]
    cap_add: [SETUID, SETGID, DAC_OVERRIDE]
    security_opt: ["no-new-privileges:true"]
    environment:
      COLA_OWNER: "$COLA_OWNER"
      COLA_HTTPS: "$COLA_HTTPS"
    command: ["python", "-IBu", "/target/gateway.py"]
    volumes:
      - "\${TRIM_APPDEST}:/target:rw"
      - "$COLA_HOME/dic-console:/console:ro"
EOF
cat > cmd/main <<'EOF'
#!/bin/sh
case "$1" in
    start|stop) exit 0 ;;
    status)
        test -S "${TRIM_APPDEST}/app.sock" && docker inspect --format '{{.State.Running}}' cola-dic-web 2>/dev/null | grep -qx true && exit 0
        exit 3 ;;
    *) exit 1 ;;
esac
EOF
chmod 755 app app/docker app/ui app/ui/images config cmd cmd/* wizard
chmod 644 manifest app/ui/config app/ui/images/*.png app/docker/docker-compose.yaml
chmod 644 app/{gateway.py,index.html,style.css,viewer.js} config/{privilege,resource}
test -s app/ui/images/icon_64.png && test -s app/ui/images/icon_256.png
find . -name .DS_Store -type f -delete
TRIM_APPDEST="$PWD/app" docker compose -f app/docker/docker-compose.yaml config --quiet
fnpack build
