package ru.garickbox.gor4akovnet

object GboxScripts {

    fun sq(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    fun sanitizeMac(raw: String): String =
        raw.trim().replace(Regex("[^0-9A-Fa-f:-]"), "").take(17)

    fun sanitizeHost(raw: String): String =
        raw.trim().replace(Regex("[^0-9.]"), "").take(15).ifBlank { "192.168.1.1" }

    fun sanitizeName(raw: String, fallback: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "").take(32).ifBlank { fallback }

    fun buildChangeRootPassScript(newPass: String): String {
        val qp = sq(newPass)
        return """
            set +e
            P=$qp
            (echo "${'$'}P"; sleep 1; echo "${'$'}P") | passwd >/dev/null 2>&1 && echo "PASS_OK" || echo "PASS_ERR"
        """.trimIndent()
    }

    fun buildFullStackInstallScript(
        routerIp: String,
        webpanelPort: Int,
        adguardPort: Int,
        nginxPort: Int,
        keendnsProxy: String,
        deviceMac: String,
        deviceStaticIp: String,
        installAdguard: Boolean,
        enableWarp: Boolean,
        installNginx: Boolean
    ): String {
        val qIp = sq(sanitizeHost(routerIp))
        val qProxy = sq(sanitizeName(keendnsProxy, "test"))
        val qMac = sq(sanitizeMac(deviceMac))
        val qDevIp = sq(sanitizeHost(deviceStaticIp))
        val aghFlag = if (installAdguard) "1" else "0"
        val warpFlag = if (enableWarp) "1" else "0"
        val ngFlag = if (installNginx) "1" else "0"

        return """__LONG__
            set +e
            export PATH="/opt/sbin:/opt/bin:/opt/usr/sbin:/opt/usr/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            mkdir -p /opt/tmp /opt/var/log /opt/var/run
            export TMPDIR=/opt/tmp

            ROUTER_IP=$qIp
            WP_PORT=$webpanelPort
            AGH_PORT=$adguardPort
            NGINX_PORT=$nginxPort
            PROXY_NAME=$qProxy
            DEV_MAC=$qMac
            DEV_IP=$qDevIp

            if [ ! -x /opt/bin/opkg ]; then
              echo "[ERR] Entware (/opt/bin/opkg) не смонтирован! Сначала завершите Шаг 4."
              exit 1
            fi

            echo "=== [1/6] Базовые пакеты Entware ==="
            opkg update || true
            opkg install curl ca-certificates ca-bundle tar gzip unzip flock coreutils-sort ipset iptables xtables-addons_legacy libmnl libnetfilter-queue libnfnetlink libcap openssl-util lighttpd lighttpd-mod-cgi nginx || true

            echo "=== [2/6] Установка zapret2 (z2k-enhanced) ==="
            Z2K_SH="/opt/tmp/z2k.sh"
            curl --resolve raw.githubusercontent.com:443:85.192.60.175 -fsSL -o "${'$'}Z2K_SH" "https://raw.githubusercontent.com/necronicle/z2k/z2k-enhanced/z2k.sh" || \
              curl -fsSL -o "${'$'}Z2K_SH" "https://raw.githubusercontent.com/necronicle/z2k/z2k-enhanced/z2k.sh" || \
              curl -fsSL -o "${'$'}Z2K_SH" "https://raw.githubusercontent.com/z2k-enhanced/z2k-enhanced/main/z2k.sh" || true
            if [ -s "${'$'}Z2K_SH" ]; then
              Z2K_AUTO_UPDATE=1 sh "${'$'}Z2K_SH" install non-interactive </dev/null >/opt/var/log/z2k-install.log 2>&1 || true
              if [ ! -d /opt/zapret2 ]; then
                Z2K_AUTO_UPDATE=1 sh "${'$'}Z2K_SH" install </dev/null >>/opt/var/log/z2k-install.log 2>&1 || true
              fi
              if [ -d /opt/zapret2 ]; then
                echo "[OK] zapret2 (z2k) установлен"
              else
                echo "[WARN] z2k.sh завершился без /opt/zapret2 (смотрите /opt/var/log/z2k-install.log)"
              fi
            else
              echo "[WARN] Не удалось скачать z2k.sh"
            fi

            if [ "$warpFlag" = "1" ] && [ -f /opt/zapret2/z2k-warp.sh ]; then
              echo "[*] Включаю WARP..."
              sh /opt/zapret2/z2k-warp.sh enable </dev/null >/dev/null 2>&1 || true
            fi

            echo "=== [3/6] Web-панель z2k (:${'$'}WP_PORT) ==="
            mkdir -p /opt/tmp/z2k-wp
            Z2K_TGZ="/opt/tmp/z2k-enhanced.tar.gz"
            if curl -fsSL -o "${'$'}Z2K_TGZ" "https://github.com/necronicle/z2k/archive/refs/heads/z2k-enhanced.tar.gz" || \
               curl -fsSL -o "${'$'}Z2K_TGZ" "https://github.com/z2k-enhanced/z2k-enhanced/archive/refs/heads/main.tar.gz"; then
              rm -rf /opt/tmp/z2k-wp/*
              tar -xzf "${'$'}Z2K_TGZ" -C /opt/tmp/z2k-wp
              WP_INST=${'$'}(find /opt/tmp/z2k-wp -path "*/webpanel/install.sh" | head -n1)
              if [ -n "${'$'}WP_INST" ]; then
                sh "${'$'}WP_INST" --port "${'$'}WP_PORT" --bind "${'$'}ROUTER_IP" </dev/null || true
              fi
            else
              echo "[WARN] Архив z2k webpanel не скачался"
            fi
            if [ -f /opt/zapret2/webpanel/lighttpd.conf ]; then
              sed -i -E "s/server\.port[[:space:]]*=.*/server.port = ${'$'}WP_PORT/" /opt/zapret2/webpanel/lighttpd.conf 2>/dev/null || true
              sed -i -E "s/server\.bind[[:space:]]*=.*/server.bind = \"${'$'}ROUTER_IP\"/" /opt/zapret2/webpanel/lighttpd.conf 2>/dev/null || true
              [ -x /opt/etc/init.d/S96z2k-webpanel ] && /opt/etc/init.d/S96z2k-webpanel restart </dev/null >/dev/null 2>&1 || true
              echo "[OK] Веб-панель z2k настроена на ${'$'}ROUTER_IP:${'$'}WP_PORT"
            else
              echo "[WARN] /opt/zapret2/webpanel/lighttpd.conf не найден"
            fi

            if [ "$aghFlag" = "1" ]; then
              echo "=== [4/6] AdGuard Home (:${'$'}AGH_PORT / DNS :53) ==="
              mkdir -p /opt/AdGuardHome
              if [ ! -x /opt/AdGuardHome/AdGuardHome ]; then
                ARCH_U=${'$'}(uname -m)
                AGH_PKG="AdGuardHome_linux_arm64.tar.gz"
                case "${'$'}ARCH_U" in
                  mips*el*|mipsel*) AGH_PKG="AdGuardHome_linux_mipsle_softfloat.tar.gz" ;;
                  mips*) AGH_PKG="AdGuardHome_linux_mips_softfloat.tar.gz" ;;
                esac
                if curl -fsSL -o /opt/tmp/agh.tar.gz "https://static.adtidy.org/adguardhome/release/${'$'}AGH_PKG" || \
                   curl -fsSL -o /opt/tmp/agh.tar.gz "https://github.com/AdguardTeam/AdGuardHome/releases/latest/download/${'$'}AGH_PKG"; then
                  tar -xzf /opt/tmp/agh.tar.gz -C /opt/tmp
                  cp -f /opt/tmp/AdGuardHome/AdGuardHome /opt/AdGuardHome/AdGuardHome
                  chmod 755 /opt/AdGuardHome/AdGuardHome
                fi
              fi

              if [ -x /opt/AdGuardHome/AdGuardHome ]; then
                [ -x /opt/etc/init.d/S99adguardhome ] && /opt/etc/init.d/S99adguardhome stop >/dev/null 2>&1 || true
                killall AdGuardHome 2>/dev/null || true
                cat > /opt/etc/init.d/S99AdGuardHome << 'AGH_INIT'
#!/bin/sh
BIN="/opt/AdGuardHome/AdGuardHome"
ARGS="-c /opt/AdGuardHome/AdGuardHome.yaml -w /opt/AdGuardHome --no-check-update"
PIDFILE="/opt/var/run/AdGuardHome.pid"
mkdir -p /opt/var/run /opt/var/log
case "${'$'}1" in
  start)
    if [ -f "${'$'}PIDFILE" ] && kill -0 "${'$'}(cat "${'$'}PIDFILE")" 2>/dev/null; then
      exit 0
    fi
    (trap "" HUP; exec "${'$'}BIN" ${'$'}ARGS </dev/null >/opt/var/log/AdGuardHome.log 2>&1) &
    echo ${'$'}! > "${'$'}PIDFILE"
    ;;
  stop)
    [ -f "${'$'}PIDFILE" ] && kill "${'$'}(cat "${'$'}PIDFILE")" 2>/dev/null || true
    killall AdGuardHome 2>/dev/null || true
    rm -f "${'$'}PIDFILE"
    ;;
  restart)
    "${'$'}0" stop
    sleep 1
    "${'$'}0" start
    ;;
  *)
    echo "Usage: ${'$'}0 {start|stop|restart}"
    ;;
esac
AGH_INIT
                chmod +x /opt/etc/init.d/S99AdGuardHome

                if [ ! -s /opt/AdGuardHome/AdGuardHome.yaml ]; then
                  cat > /opt/AdGuardHome/AdGuardHome.yaml << AGH_CFG
http:
  address: 0.0.0.0:${'$'}AGH_PORT
dns:
  bind_hosts:
    - 0.0.0.0
  port: 53
  bootstrap_dns:
    - 1.1.1.1
    - 77.88.8.8
  upstream_dns:
    - https://dns.adguard-dns.com/dns-query
    - https://cloudflare-dns.com/dns-query
  fallback_dns:
    - 77.88.8.8
    - 1.1.1.1
filtering:
  protection_enabled: true
  filtering_enabled: true
schema_version: 29
AGH_CFG
                fi

                LD_LIBRARY_PATH= /bin/ndmc -c "opkg dns-override" >/dev/null 2>&1 || true
                sleep 2
                /opt/etc/init.d/S99AdGuardHome restart
                i=0
                while [ "${'$'}i" -lt 8 ]; do
                  netstat -lnt 2>/dev/null | grep -q ":${'$'}AGH_PORT " && break
                  sleep 1
                  i=${'$'}((i + 1))
                done

                if nslookup ya.ru 127.0.0.1 >/dev/null 2>&1 && (curl -fsS --max-time 6 http://connectivitycheck.gstatic.com/generate_204 >/dev/null 2>&1 || curl -fsS --max-time 6 https://ya.ru >/dev/null 2>&1 || curl -fsS -k --max-time 6 https://ya.ru >/dev/null 2>&1); then
                  echo "[OK] AdGuard Home запущен и DNS/интернет работают!"
                  curl -fsS -X POST "http://127.0.0.1:${'$'}AGH_PORT/control/filtering/add_url" -H "Content-Type: application/json" -d '{"name":"HaGeZi Multi PRO","url":"https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/adblock/pro.txt","whitelist":false}' >/dev/null 2>&1 || true
                  curl -fsS -X POST "http://127.0.0.1:${'$'}AGH_PORT/control/filtering/add_url" -H "Content-Type: application/json" -d '{"name":"AdGuard Russian Filter","url":"https://adguardteam.github.io/HostlistsRegistry/assets/filter_1.txt","whitelist":false}' >/dev/null 2>&1 || true
                else
                  echo "[WARN] DNS/интернет не ответили после opkg dns-override — авто-откат DNS на роутер!"
                  /opt/etc/init.d/S99AdGuardHome stop >/dev/null 2>&1 || true
                  LD_LIBRARY_PATH= /bin/ndmc -c "no opkg dns-override" >/dev/null 2>&1 || true
                  LD_LIBRARY_PATH= /bin/ndmc -c "system configuration save" >/dev/null 2>&1 || true
                fi
              else
                echo "[WARN] AdGuardHome не скачался"
              fi
            fi

            if [ "$ngFlag" = "1" ]; then
              echo "=== [5/6] nginx (:${'$'}NGINX_PORT) + KeenDNS (${'$'}PROXY_NAME) + статика (${'$'}DEV_IP) ==="
              DOCROOT=${'$'}(find /tmp/mnt -maxdepth 3 -type d -path "*/Gor4akov/test" 2>/dev/null | head -n1)
              if [ -z "${'$'}DOCROOT" ]; then
                MNT=${'$'}(ls -d /tmp/mnt/EXT4* 2>/dev/null | head -n1)
                DOCROOT="${'$'}{MNT:-/opt/www}/Gor4akov/test"
                mkdir -p "${'$'}DOCROOT"
                [ -f "${'$'}DOCROOT/index.html" ] || echo "<h1>Gor4akov Site OK</h1>" > "${'$'}DOCROOT/index.html"
              fi
              if [ "${'$'}NGINX_PORT" != "80" ] && [ -f /opt/etc/nginx/nginx.conf ]; then
                [ -f /opt/etc/nginx/nginx.conf.orig ] || cp /opt/etc/nginx/nginx.conf /opt/etc/nginx/nginx.conf.orig
                sed -i -E 's/^([[:space:]]*listen[[:space:]]+(\[::\]:)?80)([[:space:];]|$)/# \1\3/' /opt/etc/nginx/nginx.conf 2>/dev/null || true
              fi
              for f in /opt/etc/nginx/conf.d/*.conf; do
                [ -f "${'$'}f" ] || continue
                [ "${'$'}(basename "${'$'}f")" = "gor4akov.conf" ] && continue
                grep -qE "listen[[:space:]]+(\[::\]:)?80([[:space:];]|$)" "${'$'}f" && mv "${'$'}f" "${'$'}f.disabled"
              done
              mkdir -p /opt/etc/nginx/conf.d
              cat > /opt/etc/nginx/conf.d/gor4akov.conf << NGINX_CFG
server {
    listen 0.0.0.0:${'$'}NGINX_PORT;
    server_name _;
    root ${'$'}DOCROOT;
    index index.html;
    location / {
        try_files ${'$'}uri ${'$'}uri/ =404;
    }
}
NGINX_CFG
              if nginx -t >/dev/null 2>&1; then
                /opt/etc/init.d/S80nginx restart </dev/null >/dev/null 2>&1 || true
                echo "[OK] nginx :${'$'}NGINX_PORT запущен (nginx -t OK)"
              else
                echo "[WARN] Ошибка конфига nginx -t:"
                nginx -t 2>&1 || true
              fi

              LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME upstream http ${'$'}ROUTER_IP ${'$'}NGINX_PORT" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME domain ndns" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME ssl redirect" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME security-level public" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME enable" >/dev/null 2>&1 || true
              echo "[OK] KeenDNS (${'$'}PROXY_NAME) -> ${'$'}ROUTER_IP:${'$'}NGINX_PORT включён"
            fi

            if [ -n "${'$'}DEV_MAC" ] && [ -n "${'$'}DEV_IP" ]; then
              LD_LIBRARY_PATH= /bin/ndmc -c "known host POCO ${'$'}DEV_MAC" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip dhcp host ${'$'}DEV_MAC ${'$'}DEV_IP" >/dev/null 2>&1 || true
            fi
            LD_LIBRARY_PATH= /bin/ndmc -c "system configuration save" >/dev/null 2>&1 || true

            echo "=== [6/6] Очистка временных файлов ==="
            rm -rf /opt/tmp/z2k-wp /opt/tmp/z2k-enhanced.tar.gz /opt/tmp/z2k.sh /opt/tmp/agh.tar.gz /opt/tmp/AdGuardHome
            echo "STACK_INSTALL_DONE"
        """.trimIndent()
    }

    fun buildSwitchLanIpScript(
        oldIp: String,
        newIp: String,
        nginxPort: Int,
        keendnsProxy: String,
        deviceMac: String,
        deviceStaticIp: String
    ): String {
        val qOld = sq(sanitizeHost(oldIp))
        val qNew = sq(sanitizeHost(newIp))
        val qProxy = sq(sanitizeName(keendnsProxy, "test"))
        val qMac = sq(sanitizeMac(deviceMac))
        val qDevIp = sq(sanitizeHost(deviceStaticIp))
        val prefix = sanitizeHost(newIp).substringBeforeLast('.', "192.168.1")

        return """
            set +e
            OLD_IP=$qOld
            NEW_IP=$qNew
            PREFIX='$prefix'
            PROXY_NAME=$qProxy
            DEV_MAC=$qMac
            DEV_IP=$qDevIp

            CFG=${'$'}(LD_LIBRARY_PATH= /bin/ndmc -c "show running-config" 2>/dev/null)
            BR=${'$'}(printf '%s\n' "${'$'}CFG" | awk -v o="${'$'}OLD_IP" '/^interface /{cur=${'$'}2} /^[ \t]+ip address / && ${'$'}3==o{print cur; exit}')
            [ -n "${'$'}BR" ] || BR="Bridge0"
            SEG=${'$'}(printf '%s\n' "${'$'}CFG" | awk -v br="${'$'}BR" '/^interface /{inbr=(${'$'}2==br)} inbr && /^[ \t]+(name|description) /{print ${'$'}2; exit}')
            [ -n "${'$'}SEG" ] || SEG="Home"
            POOL=${'$'}(printf '%s\n' "${'$'}CFG" | awk -v br="${'$'}BR" -v seg="${'$'}SEG" '/^ip dhcp pool /{cur=${'$'}4} /^[ \t]+bind / && (${'$'}2==br || ${'$'}2==seg){print cur; exit}')
            [ -n "${'$'}POOL" ] || POOL="_WEBADMIN"

            if [ -f /opt/zapret2/webpanel/lighttpd.conf ]; then
              sed -i "s/server\.bind = .*/server.bind = \"${'$'}NEW_IP\"/" /opt/zapret2/webpanel/lighttpd.conf
              /opt/etc/init.d/S96z2k-webpanel restart </dev/null >/dev/null 2>&1 || true
            fi

            LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME upstream http ${'$'}NEW_IP $nginxPort" >/dev/null 2>&1 || true
            LD_LIBRARY_PATH= /bin/ndmc -c "ip http proxy ${'$'}PROXY_NAME enable" >/dev/null 2>&1 || true
            if [ -n "${'$'}DEV_MAC" ] && [ -n "${'$'}DEV_IP" ]; then
              LD_LIBRARY_PATH= /bin/ndmc -c "known host POCO ${'$'}DEV_MAC" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "ip dhcp host ${'$'}DEV_MAC ${'$'}DEV_IP" >/dev/null 2>&1 || true
            fi

            HAS_DEF_GW=${'$'}(printf '%s\n' "${'$'}CFG" | awk -v p="${'$'}POOL" -v o="${'$'}OLD_IP" '/^ip dhcp pool /{inp=(${'$'}4==p)} inp && /^[ \t]+default-router / && ${'$'}2==o{print "1"; exit}')
            HAS_POOL_DNS=${'$'}(printf '%s\n' "${'$'}CFG" | awk -v p="${'$'}POOL" -v o="${'$'}OLD_IP" '/^ip dhcp pool /{inp=(${'$'}4==p)} inp && /^[ \t]+dns-server / && ${'$'}2==o{print "1"; exit}')

            (
              sleep 1
              LD_LIBRARY_PATH= /bin/ndmc -c "ip dhcp pool ${'$'}POOL range ${'$'}{PREFIX}.33 ${'$'}{PREFIX}.254" >/dev/null 2>&1 || true
              [ -n "${'$'}HAS_DEF_GW" ] && LD_LIBRARY_PATH= /bin/ndmc -c "ip dhcp pool ${'$'}POOL default-router ${'$'}NEW_IP" >/dev/null 2>&1 || true
              [ -n "${'$'}HAS_POOL_DNS" ] && LD_LIBRARY_PATH= /bin/ndmc -c "ip dhcp pool ${'$'}POOL dns-server ${'$'}NEW_IP" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "interface ${'$'}BR ip address ${'$'}NEW_IP 255.255.255.0" >/dev/null 2>&1 || true
              LD_LIBRARY_PATH= /bin/ndmc -c "system configuration save" >/dev/null 2>&1 || true
            ) </dev/null >/dev/null 2>&1 &

            echo "SWITCH_SCHEDULED|BR=${'$'}BR|SEG=${'$'}SEG|POOL=${'$'}POOL|NEW_IP=${'$'}NEW_IP"
        """.trimIndent()
    }

    val DASHBOARD_SCRIPT = """
        set +e
        u1=${'$'}(awk '/^cpu /{print ${'$'}2+${'$'}3+${'$'}4+${'$'}5+${'$'}6+${'$'}7+${'$'}8, ${'$'}5}' /proc/stat)
        sleep 1
        u2=${'$'}(awk '/^cpu /{print ${'$'}2+${'$'}3+${'$'}4+${'$'}5+${'$'}6+${'$'}7+${'$'}8, ${'$'}5}' /proc/stat)
        t1=${'$'}(echo "${'$'}u1" | awk '{print ${'$'}1}'); i1=${'$'}(echo "${'$'}u1" | awk '{print ${'$'}2}')
        t2=${'$'}(echo "${'$'}u2" | awk '{print ${'$'}1}'); i2=${'$'}(echo "${'$'}u2" | awk '{print ${'$'}2}')
        dt=${'$'}((t2 - t1)); di=${'$'}((i2 - i1))
        [ "${'$'}dt" -gt 0 ] && cpu=${'$'}(((dt - di) * 100 / dt)) || cpu=0
        mem_tot=${'$'}(awk '/MemTotal/{print int(${'$'}2/1024)}' /proc/meminfo)
        mem_avail=${'$'}(awk '/MemAvailable/{print int(${'$'}2/1024)}' /proc/meminfo)
        [ -z "${'$'}mem_avail" ] && mem_avail=${'$'}(awk '/MemFree/{print int(${'$'}2/1024)}' /proc/meminfo)
        mem_used=${'$'}((mem_tot - mem_avail))
        sw_used=${'$'}(awk 'NR>1{u+=${'$'}4} END{print int(u/1024)}' /proc/swaps 2>/dev/null || echo 0)
        sw_tot=${'$'}(awk 'NR>1{t+=${'$'}3} END{print int(t/1024)}' /proc/swaps 2>/dev/null || echo 0)
        temp=0
        for f in /sys/class/thermal/thermal_zone*/temp; do
            [ -r "${'$'}f" ] || continue
            v=${'$'}(cat "${'$'}f" 2>/dev/null | tr -dc '0-9')
            [ -n "${'$'}v" ] || continue
            [ "${'$'}v" -gt 1000 ] && v=${'$'}((v / 1000))
            [ "${'$'}v" -gt "${'$'}temp" ] && [ "${'$'}v" -lt 130 ] && temp=${'$'}v
        done
        ct_cur=${'$'}(cat /proc/sys/net/netfilter/nf_conntrack_count 2>/dev/null || echo 0)
        ct_max=${'$'}(cat /proc/sys/net/netfilter/nf_conntrack_max 2>/dev/null || echo 0)
        load=${'$'}(awk '{print ${'$'}1" "${'$'}2" "${'$'}3}' /proc/loadavg 2>/dev/null || echo "-")
        up_s=${'$'}(awk '{print int(${'$'}1)}' /proc/uptime 2>/dev/null || echo 0)
        up_d=${'$'}((up_s / 86400)); up_h=${'$'}(((up_s % 86400) / 3600)); up_m=${'$'}(((up_s % 3600) / 60))
        opt_df=${'$'}(df -Pm /opt 2>/dev/null | awk 'NR==2{print ${'$'}4"|"${'$'}2"|"${'$'}1}')
        [ -z "${'$'}opt_df" ] && opt_df="0|0|-"
        arch=${'$'}(uname -m)
        host=${'$'}(cat /proc/sys/kernel/hostname 2>/dev/null || hostname)
        fw=${'$'}(LD_LIBRARY_PATH= /bin/ndmc -c "show version" 2>/dev/null | awk -F: '/title|release/{gsub(/^[ \t]+/,"",${'$'}2); print ${'$'}2; exit}')
        echo "DASH|${'$'}cpu|${'$'}mem_used|${'$'}mem_tot|${'$'}sw_used|${'$'}sw_tot|${'$'}temp|${'$'}ct_cur|${'$'}ct_max|${'$'}load|${'$'}up_d|${'$'}up_h|${'$'}up_m|${'$'}opt_df|${'$'}arch|${'$'}host|${'$'}fw"
    """.trimIndent()

    fun serviceRadarScript(webpanelPort: Int, nginxPort: Int): String = """
        set +e
        ent=0; [ -x /opt/bin/opkg ] && ent=1
        z2k_inst=0; [ -d /opt/zapret2 ] && z2k_inst=1
        ps_w=${'$'}(ps w 2>/dev/null || ps 2>/dev/null)
        ns_l=${'$'}(netstat -lnt 2>/dev/null)
        nfq_cnt=${'$'}(echo "${'$'}ps_w" | grep -c '[n]fqws2' | head -n1 | tr -dc '0-9'); [ -z "${'$'}nfq_cnt" ] && nfq_cnt=0
        nfq=0; [ "${'$'}nfq_cnt" -gt 0 ] 2>/dev/null && nfq=1
        z2k_mode=${'$'}(awk -F= '/^MODE=|^Z2K_PRESET=/{v=${'$'}2} END{gsub(/["'"'"']/,"",v); print (v==""?"auto":v)}' /opt/zapret2/config 2>/dev/null)
        ipt_cnt=${'$'}(iptables -t mangle -S 2>/dev/null | grep -c NFQUEUE | head -n1 | tr -dc '0-9'); [ -z "${'$'}ipt_cnt" ] && ipt_cnt=0
        wp_run=0; echo "${'$'}ns_l" | grep -q ":$webpanelPort " && wp_run=1
        agh_inst=0; { [ -x /opt/AdGuardHome/AdGuardHome ] || [ -x /opt/sbin/AdGuardHome ] || [ -x /opt/bin/AdGuardHome ]; } && agh_inst=1
        agh_run=0; echo "${'$'}ps_w" | grep -q '[A]dGuardHome' && agh_run=1
        cfg=${'$'}(LD_LIBRARY_PATH= /bin/ndmc -c "show running-config" 2>/dev/null)
        dns_ov=0; echo "${'$'}cfg" | grep -q "opkg dns-override" && dns_ov=1
        warp_inst=0; { [ -x /opt/sbin/z2k-warpd ] || [ -f /opt/zapret2/z2k-warp.sh ]; } && warp_inst=1
        warp_run=0; echo "${'$'}ps_w" | grep -q '[z]2k-warpd' && warp_run=1
        tg_run=0; echo "${'$'}ps_w" | grep -q '[t]g-mtproxy-client' && tg_run=1
        ng_run=0; { echo "${'$'}ns_l" | grep -q ":$nginxPort " || echo "${'$'}ps_w" | grep -q '[n]ginx'; } && ng_run=1
        db_run=0; echo "${'$'}ps_w" | grep -q '[d]ropbear' && db_run=1
        echo "SVC|${'$'}ent|${'$'}z2k_inst|${'$'}nfq|${'$'}z2k_mode|${'$'}nfq_cnt|${'$'}ipt_cnt|${'$'}wp_run|${'$'}agh_inst|${'$'}agh_run|${'$'}dns_ov|${'$'}warp_inst|${'$'}warp_run|${'$'}tg_run|${'$'}ng_run|${'$'}db_run"
    """.trimIndent()

    val CLIENTS_SCRIPT = """
        set +e
        LD_LIBRARY_PATH= /bin/ndmc -c "show ip hotspot" 2>/dev/null | awk '
            function trim(s) { sub(/^[ \t\r]+/, "", s); sub(/[ \t\r]+${'$'}/, "", s); return s }
            function flush() {
                if (mac != "") {
                    gsub(/\|/, "_", name); gsub(/\|/, "_", seg); gsub(/\|/, "_", pol)
                    printf "HOST|%s|%s|%s|%s|%s|%d|%d\n", mac, (ip==""?"-":ip), (name==""?mac:name), (seg==""?"Home":seg), (pol==""?"Default":pol), active+0, static_dhcp+0
                }
            }
            /^[ \t]*mac[ \t]*:/ { flush(); mac=trim(${'$'}2); for(i=3;i<=NF;i++) mac=mac""${'$'}i; ip=""; name=""; seg=""; pol=""; active=0; static_dhcp=0 }
            /^[ \t]*ip[ \t]*:/ { ip=trim(substr(${'$'}0, index(${'$'}0, ":")+1)) }
            /^[ \t]*name[ \t]*:/ { name=trim(substr(${'$'}0, index(${'$'}0, ":")+1)) }
            /^[ \t]*hostname[ \t]*:/ { if (name=="") name=trim(substr(${'$'}0, index(${'$'}0, ":")+1)) }
            /^[ \t]*interface[ \t]*:/ { seg=trim(substr(${'$'}0, index(${'$'}0, ":")+1)) }
            /^[ \t]*policy[ \t]*:/ { pol=trim(substr(${'$'}0, index(${'$'}0, ":")+1)) }
            /^[ \t]*active[ \t]*:/ { v=tolower(trim(substr(${'$'}0, index(${'$'}0, ":")+1))); if (v=="yes" || v=="true") active=1 }
            /^[ \t]*registered[ \t]*:/ { v=tolower(trim(substr(${'$'}0, index(${'$'}0, ":")+1))); if (v=="yes" || v=="true") static_dhcp=1 }
            END { flush() }
        '
    """.trimIndent()

    val VERIFY_BYPASS_SCRIPT = """
        set +e
        echo "=== DNS на роутере (127.0.0.1) ==="
        nslookup doubleclick.net 127.0.0.1 2>/dev/null | grep -E "Address|Name" | head -n 4
        nslookup ya.ru 127.0.0.1 2>/dev/null | grep -E "Address|Name" | head -n 4
        echo "=== Проверка сайтов (HTTPS) ==="
        for host in youtube.com discord.com instagram.com x.com rutracker.org chatgpt.com ya.ru; do
            code=${'$'}(curl -sI -L --connect-timeout 4 --max-time 6 -o /dev/null -w "%{http_code}" "https://${'$'}host" 2>/dev/null || echo "000")
            echo "${'$'}host -> HTTP ${'$'}code"
        done
    """.trimIndent()

    fun readLogScript(source: String): String = when (source) {
        "agh" -> "tail -n 60 /opt/var/log/AdGuardHome.log 2>/dev/null || echo 'Лог AdGuardHome пока пуст'"
        "z2k" -> "tail -n 60 /opt/var/log/z2k-install.log 2>/dev/null || ps w | grep nfqws2"
        "nginx" -> "tail -n 60 /opt/var/log/nginx/error.log 2>/dev/null || echo 'Ошибок nginx нет'"
        else -> "LD_LIBRARY_PATH= /bin/ndmc -c 'show log' 2>/dev/null | tail -n 60"
    }
}
