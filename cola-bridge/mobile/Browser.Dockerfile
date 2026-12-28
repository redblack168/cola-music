FROM python:3.12-slim
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/cola-browsers PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN sed -i 's|http://deb.debian.org|https://deb.debian.org|g' /etc/apt/sources.list.d/debian.sources
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends libatomic1 xvfb x11vnc novnc websockify fonts-noto-cjk xauth
RUN pip install --no-cache-dir playwright==1.66.1
RUN python -m playwright install-deps firefox
RUN python -m playwright install firefox \
    && chmod -R a+rX /opt/cola-browsers
USER 1000:1001
ENV HOME=/profile
CMD ["xvfb-run", "-a", "-s", "-screen 0 1280x800x24 -nolisten tcp", "python", "-IB", "/app/dic_browser.py"]
