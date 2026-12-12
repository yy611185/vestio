FROM caddy:2-alpine
ENV XDG_DATA_HOME=/state/data XDG_CONFIG_HOME=/state/config
RUN mkdir -p /state/data /state/config && chown -R 10001:10001 /state
COPY Caddyfile /etc/caddy/Caddyfile
USER 10001:10001
