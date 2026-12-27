#!/bin/sh
exec </dev/null >>/run/agente.log 2>&1
exec /usr/bin/python3 -I -S -u /etc/quil/agente.py /dev/ttyS1
