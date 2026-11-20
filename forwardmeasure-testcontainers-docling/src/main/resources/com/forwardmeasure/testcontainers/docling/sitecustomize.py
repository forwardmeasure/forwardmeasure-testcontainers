# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License. You may obtain a copy of the License at
#
#     https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Test containers only (forwardmeasure-testcontainers DoclingTestContainer), never production.
#
# docling-core fetches a source URL only from globally routable addresses: _is_address_safe is
# checked for every address the URL's host resolves to, and again at connect time. A test serves
# its documents from the Docker host, which the container reaches as host.testcontainers.internal,
# a private address that guard refuses, so every conversion came back empty ("URL is not allowed").
# This admits exactly the addresses that one name resolves to inside the container; every other
# address is still decided by docling-core's own guard.
import ipaddress
import socket

import docling_core.utils.file as _docling_file

if not callable(getattr(_docling_file, "_is_address_safe", None)):
    # The pinned image changed its guard: fail at start-up, never convert with the test host refused.
    raise RuntimeError("docling_core.utils.file._is_address_safe is gone; update this override")

try:
    _TEST_HOST_ADDRESSES = {
        ipaddress.ip_address(info[4][0])
        for info in socket.getaddrinfo("host.testcontainers.internal", None)
    }
except OSError:
    _TEST_HOST_ADDRESSES = set()

_guarded = _docling_file._is_address_safe


def _is_address_safe(ip):
    return ip in _TEST_HOST_ADDRESSES or _guarded(ip)


_docling_file._is_address_safe = _is_address_safe
