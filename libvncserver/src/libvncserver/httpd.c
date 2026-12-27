/*
 * httpd.c - a simple HTTP server
 */

/*
 *  Copyright (C) 2011-2012 Christian Beier <dontmind@freeshell.org>
 *  Copyright (C) 2002 RealVNC Ltd.
 *  Copyright (C) 1999 AT&T Laboratories Cambridge.  All Rights Reserved.
 *
 *  This is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This software is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this software; if not, write to the Free Software
 *  Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307,
 *  USA.
 */

#ifdef __STRICT_ANSI__
#define _BSD_SOURCE
#define _POSIX_SOURCE
#endif

#include <rfb/rfb.h>

#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef LIBVNCSERVER_HAVE_UNISTD_H
#include <unistd.h>
#endif
#ifdef LIBVNCSERVER_HAVE_SYS_TYPES_H
#include <sys/types.h>
#endif
#ifdef LIBVNCSERVER_HAVE_FCNTL_H
#include <fcntl.h>
#endif
#include <errno.h>
#ifdef LIBVNCSERVER_HAVE_SYS_TIME_H
#include <sys/time.h>
#endif
#ifndef WIN32
#include <sys/stat.h>
#include <sys/socket.h>
#include <netinet/tcp.h>
#endif

#ifdef WIN32
#include <io.h>
#define strcasecmp _stricmp
#if defined(_MSC_VER)
#include <BaseTsd.h> /* For the missing ssize_t */
#define ssize_t SSIZE_T
#define read _read /* Prevent POSIX deprecation warnings */
#endif
#else
#include <pwd.h>
#endif

#include "sockets.h"
#include "private.h"

#ifdef USE_LIBWRAP
#include <tcpd.h>
#endif


#define NOT_FOUND_BODY \
    "<HEAD><TITLE>File Not Found</TITLE></HEAD>\n" \
    "<BODY><H1>File Not Found</H1></BODY>\n"
#define NOT_FOUND_STR "HTTP/1.1 404 Not Found\r\nContent-Type: text/html\r\nContent-Length: 78\r\nConnection: close\r\n\r\n" \
    NOT_FOUND_BODY

#define INVALID_REQUEST_BODY \
    "<HEAD><TITLE>Invalid Request</TITLE></HEAD>\n" \
    "<BODY><H1>Invalid request</H1></BODY>\n"
#define INVALID_REQUEST_STR "HTTP/1.1 400 Invalid Request\r\nContent-Type: text/html\r\nContent-Length: 84\r\nConnection: close\r\n\r\n" \
    INVALID_REQUEST_BODY

#define MAX_HTTP_WORKERS 32

static rfbBool compareAndSkip(char **ptr, const char *str);
static rfbBool parseParams(const char *request, char *result, int max_bytes);
static rfbBool validateString(char *str);

#ifdef LIBVNCSERVER_HAVE_LIBPTHREAD
static pthread_mutex_t httpWorkersMutex = PTHREAD_MUTEX_INITIALIZER;
static int httpActiveWorkers = 0;
#endif

typedef struct {
    rfbSocket sock;
#ifdef LIBVNCSERVER_IPv6
    struct sockaddr_storage addr;
#else
    struct sockaddr_in addr;
#endif
    socklen_t addrlen;
    char httpDir[384];
    char desktopName[256];
    char thisHost[256];
    int width;
    int height;
    int port;
} httpJob;

static rfbBool
httpSendAll(rfbSocket sock, const char *data, size_t len)
{
    while (len > 0) {
#ifdef MSG_NOSIGNAL
        ssize_t n = send(sock, data, len, MSG_NOSIGNAL);
#else
        ssize_t n = send(sock, data, len, 0);
#endif
        if (n > 0) {
            data += n;
            len -= (size_t)n;
        } else if (n < 0 && errno == EINTR) {
            continue;
        } else {
            return FALSE;
        }
    }
    return TRUE;
}

/*
 * Half-close our write side and wait briefly for the peer to finish reading
 * and close before calling close().
 *
 * Why: closing immediately while >IW10 bytes (~13 KB) are still unACKed in the
 * kernel send buffer turns the socket into a kernel orphan in FIN_WAIT_1
 * (sk_socket == NULL, uid == 0). On Android 7 (Linux 3.18 with Battery Saver /
 * netd xt_owner rules), orphaned sockets stop receiving ACKs after the initial
 * congestion window and abort with ECONNRESET ~7 s later, truncating vnc.html,
 * base.css, and ui.js. With Content-Length + Connection: close, the browser
 * closes immediately after reading the last byte so drain finishes in ms.
 */
static void
httpGracefulClose(rfbSocket sock)
{
#ifndef WIN32
    struct timeval tv;
    char drain[256];
    shutdown(sock, SHUT_WR);
    tv.tv_sec = 5;
    tv.tv_usec = 0;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, (const void *)&tv, sizeof(tv));
    while (1) {
        ssize_t r = recv(sock, drain, sizeof(drain), 0);
        if (r > 0) continue;
        if (r < 0 && errno == EINTR) continue;
        break;
    }
#endif
    rfbCloseSocket(sock);
}

static const char *
httpContentType(const char *fname)
{
    const char *ext = strrchr(fname, '.');
    if (!ext) return "application/octet-stream";
    if (strcasecmp(ext, ".vnc") == 0 || strcasecmp(ext, ".html") == 0 || strcasecmp(ext, ".htm") == 0)
        return "text/html; charset=utf-8";
    if (strcasecmp(ext, ".css") == 0)
        return "text/css; charset=utf-8";
    if (strcasecmp(ext, ".js") == 0 || strcasecmp(ext, ".mjs") == 0)
        return "application/javascript; charset=utf-8";
    if (strcasecmp(ext, ".json") == 0)
        return "application/json; charset=utf-8";
    if (strcasecmp(ext, ".svg") == 0)
        return "image/svg+xml";
    if (strcasecmp(ext, ".png") == 0)
        return "image/png";
    if (strcasecmp(ext, ".ico") == 0)
        return "image/x-icon";
    if (strcasecmp(ext, ".woff") == 0)
        return "font/woff";
    if (strcasecmp(ext, ".woff2") == 0)
        return "font/woff2";
    if (strcasecmp(ext, ".ttf") == 0)
        return "font/ttf";
    if (strcasecmp(ext, ".oga") == 0 || strcasecmp(ext, ".ogg") == 0)
        return "audio/ogg";
    if (strcasecmp(ext, ".mp3") == 0)
        return "audio/mpeg";
    return "application/octet-stream";
}

static void
httpAppendStr(char **out, size_t *len, size_t *cap, const char *s, size_t n)
{
    if (*len + n + 1 > *cap) {
        size_t next = (*cap == 0) ? 4096 : (*cap * 2);
        while (next < *len + n + 1) next *= 2;
        char *grown = (char *)realloc(*out, next);
        if (!grown) return;
        *out = grown;
        *cap = next;
    }
    memcpy(*out + *len, s, n);
    *len += n;
    (*out)[*len] = '\0';
}

static void
httpServeJob(httpJob *job)
{
    rfbSocket sock = job->sock;
    char reqBuf[8192];
    size_t reqFilled = 0;
    char method[16];
    char reqTarget[512];
    char fullFname[896];
    char params[1024];
    char header[512];
    char *fname;
    char *qmark;
    rfbBool isHead = FALSE;
    rfbBool performSubstitutions = FALSE;
    FILE *fd = NULL;
    struct stat st;
    int one = 1;
#ifndef WIN32
    struct timeval tv;
    tv.tv_sec = 10;
    tv.tv_usec = 0;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, (const void *)&tv, sizeof(tv));
    setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, (const void *)&tv, sizeof(tv));
    setsockopt(sock, IPPROTO_TCP, TCP_NODELAY, (const void *)&one, sizeof(one));
#else
    (void)one;
#endif

    /* Read HTTP request headers */
    while (1) {
        ssize_t got;
        if (reqFilled >= sizeof(reqBuf) - 1) {
            rfbErr("httpd: HTTP request too long\n");
            httpSendAll(sock, INVALID_REQUEST_STR, strlen(INVALID_REQUEST_STR));
            httpGracefulClose(sock);
            return;
        }
        got = recv(sock, reqBuf + reqFilled, sizeof(reqBuf) - 1 - reqFilled, 0);
        if (got < 0) {
            if (errno == EINTR) continue;
            rfbLogPerror("httpd: read");
            rfbCloseSocket(sock);
            return;
        }
        if (got == 0) {
            rfbCloseSocket(sock);
            return;
        }
        reqFilled += (size_t)got;
        reqBuf[reqFilled] = '\0';
        if (strstr(reqBuf, "\r\n\r\n") || strstr(reqBuf, "\n\n") ||
            strstr(reqBuf, "\r\r") || strstr(reqBuf, "\n\r\n\r")) {
            break;
        }
    }

    reqBuf[strcspn(reqBuf, "\r\n")] = '\0';
    if (sscanf(reqBuf, "%15s %511s HTTP/1.", method, reqTarget) != 2) {
        rfbErr("httpd: couldn't parse request line\n");
        httpSendAll(sock, INVALID_REQUEST_STR, strlen(INVALID_REQUEST_STR));
        httpGracefulClose(sock);
        return;
    }

    if (strcmp(method, "HEAD") == 0) {
        isHead = TRUE;
    } else if (strcmp(method, "GET") != 0) {
        httpSendAll(sock, INVALID_REQUEST_STR, strlen(INVALID_REQUEST_STR));
        httpGracefulClose(sock);
        return;
    }

    if (reqTarget[0] != '/') {
        httpSendAll(sock, NOT_FOUND_STR, strlen(NOT_FOUND_STR));
        httpGracefulClose(sock);
        return;
    }

#ifdef LIBVNCSERVER_IPv6
    {
        char host[1024];
        if (getnameinfo((struct sockaddr *)&job->addr, job->addrlen, host, sizeof(host), NULL, 0, NI_NUMERICHOST) != 0) {
            host[0] = '\0';
        }
        rfbLog("httpd: %s '%s' for %s\n", method, reqTarget + 1, host);
    }
#else
    rfbLog("httpd: %s '%s' for %s\n", method, reqTarget + 1, inet_ntoa(job->addr.sin_addr));
#endif

    params[0] = '\0';
    qmark = strchr(reqTarget, '?');
    if (qmark != NULL) {
        *qmark = '\0';
        if (!parseParams(qmark + 1, params, sizeof(params))) {
            params[0] = '\0';
        }
    }

    if (strstr(reqTarget, "..")) {
        rfbErr("httpd: URL should not contain '..'\n");
        httpSendAll(sock, NOT_FOUND_STR, strlen(NOT_FOUND_STR));
        httpGracefulClose(sock);
        return;
    }

    if (strcmp(reqTarget, "/") == 0) {
        strcpy(reqTarget, "/index.vnc");
    }

    if (strlen(reqTarget) >= 4 && strcasecmp(&reqTarget[strlen(reqTarget) - 4], ".vnc") == 0) {
        performSubstitutions = TRUE;
    }

    if (snprintf(fullFname, sizeof(fullFname), "%s%s", job->httpDir, reqTarget) >= (int)sizeof(fullFname)) {
        httpSendAll(sock, NOT_FOUND_STR, strlen(NOT_FOUND_STR));
        httpGracefulClose(sock);
        return;
    }
    fname = reqTarget;

    fd = fopen(fullFname, "rb");
    if (!fd) {
        rfbLogPerror("httpd: open");
        httpSendAll(sock, NOT_FOUND_STR, strlen(NOT_FOUND_STR));
        httpGracefulClose(sock);
        return;
    }

#ifndef WIN32
    if (fstat(fileno(fd), &st) != 0 || !S_ISREG(st.st_mode)) {
        fclose(fd);
        httpSendAll(sock, NOT_FOUND_STR, strlen(NOT_FOUND_STR));
        httpGracefulClose(sock);
        return;
    }
#endif

    if (performSubstitutions) {
        size_t fileLen = (size_t)st.st_size;
        char *src = NULL;
        char *out = NULL;
        size_t outLen = 0, outCap = 0;
        char str[256 + 32];
#ifndef WIN32
        char *user = getenv("USER");
#endif
        if (fileLen > 256 * 1024) {
            fclose(fd);
            httpSendAll(sock, NOT_FOUND_STR, strlen(NOT_FOUND_STR));
            httpGracefulClose(sock);
            return;
        }
        src = (char *)malloc(fileLen + 1);
        if (!src) {
            fclose(fd);
            rfbCloseSocket(sock);
            return;
        }
        size_t nread = fread(src, 1, fileLen, fd);
        fclose(fd);
        src[nread] = '\0';

        char *ptr = src;
        char *dollar;
        while ((dollar = strchr(ptr, '$')) != NULL) {
            httpAppendStr(&out, &outLen, &outCap, ptr, (size_t)(dollar - ptr));
            ptr = dollar;
            if (compareAndSkip(&ptr, "$WIDTH")) {
                snprintf(str, sizeof(str), "%d", job->width);
                httpAppendStr(&out, &outLen, &outCap, str, strlen(str));
            } else if (compareAndSkip(&ptr, "$HEIGHT")) {
                snprintf(str, sizeof(str), "%d", job->height);
                httpAppendStr(&out, &outLen, &outCap, str, strlen(str));
            } else if (compareAndSkip(&ptr, "$APPLETWIDTH")) {
                snprintf(str, sizeof(str), "%d", job->width);
                httpAppendStr(&out, &outLen, &outCap, str, strlen(str));
            } else if (compareAndSkip(&ptr, "$APPLETHEIGHT")) {
                snprintf(str, sizeof(str), "%d", job->height + 32);
                httpAppendStr(&out, &outLen, &outCap, str, strlen(str));
            } else if (compareAndSkip(&ptr, "$PORT")) {
                snprintf(str, sizeof(str), "%d", job->port);
                httpAppendStr(&out, &outLen, &outCap, str, strlen(str));
            } else if (compareAndSkip(&ptr, "$DESKTOP")) {
                httpAppendStr(&out, &outLen, &outCap, job->desktopName, strlen(job->desktopName));
            } else if (compareAndSkip(&ptr, "$DISPLAY")) {
                snprintf(str, sizeof(str), "%s:%d", job->thisHost, job->port - 5900);
                httpAppendStr(&out, &outLen, &outCap, str, strlen(str));
            } else if (compareAndSkip(&ptr, "$USER")) {
#ifndef WIN32
                if (user) httpAppendStr(&out, &outLen, &outCap, user, strlen(user));
                else
#endif
                    httpAppendStr(&out, &outLen, &outCap, "?", 1);
            } else if (compareAndSkip(&ptr, "$PARAMS")) {
                if (params[0] != '\0')
                    httpAppendStr(&out, &outLen, &outCap, params, strlen(params));
            } else {
                if (!compareAndSkip(&ptr, "$$"))
                    ptr++;
                httpAppendStr(&out, &outLen, &outCap, "$", 1);
            }
        }
        httpAppendStr(&out, &outLen, &outCap, ptr, (size_t)((src + nread) - ptr));
        free(src);

        int hlen = snprintf(header, sizeof(header),
                "HTTP/1.1 200 OK\r\n"
                "Content-Type: %s\r\n"
                "Content-Length: %zu\r\n"
                "Cache-Control: no-cache\r\n"
                "Connection: close\r\n\r\n",
                httpContentType(fname), outLen);
        if (hlen > 0 && httpSendAll(sock, header, (size_t)hlen) && !isHead && out && outLen > 0) {
            httpSendAll(sock, out, outLen);
        }
        free(out);
        httpGracefulClose(sock);
        return;
    }

    {
        int hlen = snprintf(header, sizeof(header),
                "HTTP/1.1 200 OK\r\n"
                "Content-Type: %s\r\n"
                "Content-Length: %lld\r\n"
                "Cache-Control: no-cache\r\n"
                "Connection: close\r\n\r\n",
                httpContentType(fname), (long long)st.st_size);
        if (hlen > 0 && httpSendAll(sock, header, (size_t)hlen) && !isHead) {
            char *chunk = (char *)malloc(16384);
            if (chunk) {
                while (1) {
                    size_t n = fread(chunk, 1, 16384, fd);
                    if (n == 0) break;
                    if (!httpSendAll(sock, chunk, n)) break;
                }
                free(chunk);
            }
        }
    }

    fclose(fd);
    httpGracefulClose(sock);
}

#ifdef LIBVNCSERVER_HAVE_LIBPTHREAD
static void *
httpWorkerThread(void *arg)
{
    httpJob *job = (httpJob *)arg;
    httpServeJob(job);
    free(job);
    pthread_mutex_lock(&httpWorkersMutex);
    httpActiveWorkers--;
    pthread_mutex_unlock(&httpWorkersMutex);
    return NULL;
}
#endif

/*
 * httpInitSockets sets up the TCP socket to listen for HTTP connections.
 */

void
rfbHttpInitSockets(rfbScreenInfoPtr rfbScreen)
{
    if (rfbScreen->httpInitDone)
	return;

    rfbScreen->httpInitDone = TRUE;

    if (!rfbScreen->httpDir)
	return;

    if (rfbScreen->httpPort == 0) {
	rfbScreen->httpPort = rfbScreen->port-100;
    }

    if ((rfbScreen->httpListenSock =
      rfbListenOnTCPPort(rfbScreen->httpPort, rfbScreen->listenInterface)) == RFB_INVALID_SOCKET) {
	rfbLogPerror("ListenOnTCPPort");
	return;
    }
    rfbLog("Listening for HTTP connections on TCP port %d\n", rfbScreen->httpPort);
    rfbLog("  URL http://%s:%d\n",rfbScreen->thisHost,rfbScreen->httpPort);

#ifdef LIBVNCSERVER_IPv6
    if (rfbScreen->http6Port == 0) {
	rfbScreen->http6Port = rfbScreen->ipv6port-100;
    }

    if ((rfbScreen->httpListen6Sock
	 = rfbListenOnTCP6Port(rfbScreen->http6Port, rfbScreen->listen6Interface)) == RFB_INVALID_SOCKET) {
      /* ListenOnTCP6Port has its own detailed error printout */
      return;
    }
    rfbLog("Listening for HTTP connections on TCP6 port %d\n", rfbScreen->http6Port);
    rfbLog("  URL http://%s:%d\n",rfbScreen->thisHost,rfbScreen->http6Port);
#endif
}

void rfbHttpShutdownSockets(rfbScreenInfoPtr rfbScreen) {
    if(rfbScreen->httpSock>-1) {
	FD_CLR(rfbScreen->httpSock,&rfbScreen->allFds);
	rfbCloseSocket(rfbScreen->httpSock);
	rfbScreen->httpSock=RFB_INVALID_SOCKET;
    }

    if(rfbScreen->httpListenSock>-1) {
	FD_CLR(rfbScreen->httpListenSock,&rfbScreen->allFds);
	rfbCloseSocket(rfbScreen->httpListenSock);
	rfbScreen->httpListenSock=RFB_INVALID_SOCKET;
    }

    if(rfbScreen->httpListen6Sock>-1) {
	FD_CLR(rfbScreen->httpListen6Sock,&rfbScreen->allFds);
	rfbCloseSocket(rfbScreen->httpListen6Sock);
	rfbScreen->httpListen6Sock=RFB_INVALID_SOCKET;
    }

    rfbScreen->httpInitDone = FALSE;
}

/*
 * rfbHttpCheckFds accepts pending HTTP connections and dispatches each on a
 * bounded detached worker thread (instead of libvncserver's legacy single-
 * httpSock model that abruptly closed active transfers whenever a browser
 * opened parallel connections for CSS/JS/images).
 */

void
rfbHttpCheckFds(rfbScreenInfoPtr rfbScreen)
{
    int accepted = 0;

    if (!rfbScreen->httpDir)
	return;

    if (rfbScreen->httpListenSock == RFB_INVALID_SOCKET &&
        rfbScreen->httpListen6Sock == RFB_INVALID_SOCKET)
	return;

    while (accepted < MAX_HTTP_WORKERS) {
	int nfds;
	fd_set fds;
	struct timeval tv;
	rfbSocket sock = RFB_INVALID_SOCKET;
#ifdef LIBVNCSERVER_IPv6
	struct sockaddr_storage addr;
#else
	struct sockaddr_in addr;
#endif
	socklen_t addrlen = sizeof(addr);
	int maxfd = -1;

#ifdef LIBVNCSERVER_HAVE_LIBPTHREAD
	pthread_mutex_lock(&httpWorkersMutex);
	int busy = httpActiveWorkers;
	pthread_mutex_unlock(&httpWorkersMutex);
	if (busy >= MAX_HTTP_WORKERS) {
	    return; /* leave queued in kernel listen backlog until a worker finishes */
	}
#endif

	FD_ZERO(&fds);
	if (rfbListenSocketIsListening(rfbScreen->httpListenSock)) {
	    FD_SET(rfbScreen->httpListenSock, &fds);
	    if ((int)rfbScreen->httpListenSock > maxfd) maxfd = (int)rfbScreen->httpListenSock;
	}
	if (rfbListenSocketIsListening(rfbScreen->httpListen6Sock)) {
	    FD_SET(rfbScreen->httpListen6Sock, &fds);
	    if ((int)rfbScreen->httpListen6Sock > maxfd) maxfd = (int)rfbScreen->httpListen6Sock;
	}
	if (maxfd < 0)
	    return;

	tv.tv_sec = 0;
	tv.tv_usec = 0;
	nfds = select(maxfd + 1, &fds, NULL, NULL, &tv);
	if (nfds <= 0) {
	    if (nfds < 0 && errno != EINTR)
		rfbLogPerror("httpCheckFds: select");
	    return;
	}

	if (rfbScreen->httpListenSock != RFB_INVALID_SOCKET && FD_ISSET(rfbScreen->httpListenSock, &fds)) {
	    sock = accept(rfbScreen->httpListenSock, (struct sockaddr *)&addr, &addrlen);
	} else if (rfbScreen->httpListen6Sock != RFB_INVALID_SOCKET && FD_ISSET(rfbScreen->httpListen6Sock, &fds)) {
	    sock = accept(rfbScreen->httpListen6Sock, (struct sockaddr *)&addr, &addrlen);
	}
	if (sock == RFB_INVALID_SOCKET) {
	    return;
	}
	accepted++;

	/* Android-On-Screen: LAN-only peer filter for the HTTP (noVNC web client)
	   listener. A FALSE verdict closes the fresh socket and keeps listening. */
	if (rfbScreen->peerFilterHook &&
	    !rfbScreen->peerFilterHook(rfbScreen, (struct sockaddr *)&addr, (int)addrlen, "http")) {
	    rfbCloseSocket(sock);
	    continue;
	}

	httpJob *job = (httpJob *)calloc(1, sizeof(httpJob));
	if (!job) {
	    rfbCloseSocket(sock);
	    continue;
	}
	job->sock = sock;
	job->addr = addr;
	job->addrlen = addrlen;
	snprintf(job->httpDir, sizeof(job->httpDir), "%s", rfbScreen->httpDir);
	snprintf(job->desktopName, sizeof(job->desktopName), "%s",
	         rfbScreen->desktopName ? rfbScreen->desktopName : "");
	snprintf(job->thisHost, sizeof(job->thisHost), "%s", rfbScreen->thisHost);
	job->width = rfbScreen->width;
	job->height = rfbScreen->height;
	job->port = rfbScreen->port;

#ifdef LIBVNCSERVER_HAVE_LIBPTHREAD
	{
	    pthread_attr_t attr;
	    pthread_t tid;
	    pthread_mutex_lock(&httpWorkersMutex);
	    httpActiveWorkers++;
	    pthread_mutex_unlock(&httpWorkersMutex);

	    pthread_attr_init(&attr);
	    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
	    if (pthread_create(&tid, &attr, httpWorkerThread, job) != 0) {
		pthread_mutex_lock(&httpWorkersMutex);
		httpActiveWorkers--;
		pthread_mutex_unlock(&httpWorkersMutex);
		free(job);
		rfbCloseSocket(sock);
	    }
	    pthread_attr_destroy(&attr);
	}
#else
	httpServeJob(job);
	free(job);
#endif
    }
}


static rfbBool
compareAndSkip(char **ptr, const char *str)
{
    if (strncmp(*ptr, str, strlen(str)) == 0) {
	*ptr += strlen(str);
	return TRUE;
    }

    return FALSE;
}

/*
 * Parse the request tail after the '?' character, and format a sequence
 * of <param> tags for inclusion into an HTML page with embedded applet.
 */

static rfbBool
parseParams(const char *request, char *result, int max_bytes)
{
    char param_request[128];
    char param_formatted[196];
    const char *tail;
    char *delim_ptr;
    char *value_str;
    int cur_bytes, len;

    result[0] = '\0';
    cur_bytes = 0;

    tail = request;
    for (;;) {
	/* Copy individual "name=value" string into a buffer */
	delim_ptr = strchr((char *)tail, '&');
	if (delim_ptr == NULL) {
	    if (strlen(tail) >= sizeof(param_request)) {
		return FALSE;
	    }
	    strcpy(param_request, tail);
	} else {
	    len = delim_ptr - tail;
	    if (len >= sizeof(param_request)) {
		return FALSE;
	    }
	    memcpy(param_request, tail, len);
	    param_request[len] = '\0';
	}

	/* Split the request into parameter name and value */
	value_str = strchr(&param_request[1], '=');
	if (value_str == NULL) {
	    return FALSE;
	}
	*value_str++ = '\0';
	if (strlen(value_str) == 0) {
	    return FALSE;
	}

	/* Validate both parameter name and value */
	if (!validateString(param_request) || !validateString(value_str)) {
	    return FALSE;
	}

	/* Prepare HTML-formatted representation of the name=value pair */
	len = sprintf(param_formatted,
		      "<PARAM NAME=\"%s\" VALUE=\"%s\">\n",
		      param_request, value_str);
	if (cur_bytes + len + 1 > max_bytes) {
	    return FALSE;
	}
	strcat(result, param_formatted);
	cur_bytes += len;

	/* Go to the next parameter */
	if (delim_ptr == NULL) {
	    break;
	}
	tail = delim_ptr + 1;
    }
    return TRUE;
}

/*
 * Check if the string consists only of alphanumeric characters, '+'
 * signs, underscores, dots, colons and square brackets.
 * Replace all '+' signs with spaces.
 */

static rfbBool
validateString(char *str)
{
    char *ptr;

    for (ptr = str; *ptr != '\0'; ptr++) {
	if (!isalnum(*ptr) && *ptr != '_' && *ptr != '.'
	    && *ptr != ':' && *ptr != '[' && *ptr != ']' ) {
	    if (*ptr == '+') {
		*ptr = ' ';
	    } else {
		return FALSE;
	    }
	}
    }
    return TRUE;
}

