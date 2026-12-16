"""
JiffBoltP2P mDNS / Zeroconf LAN Auto-Discovery Engine
Publishes and listens for `_jiffboltp2p._tcp.local.` services across the local subnet.
"""

import socket
import logging
from typing import Optional, Callable, List
from zeroconf import IPVersion, InterfaceChoice, ServiceInfo, Zeroconf, ServiceBrowser, ServiceStateChange
from core.network_server import get_all_lan_ips

SERVICE_TYPE = "_jiffboltp2p._tcp.local."
LEGACY_SERVICE_TYPE = "_boltp2p._tcp.local."
logger = logging.getLogger("JiffBoltP2P.Discovery")


def get_local_ip() -> str:
    """Resolve primary local network IP address."""
    return get_all_lan_ips()[0]


class DiscoveryManager:
    def __init__(self, device_name: str, port: int = 58241, on_peer_found: Optional[Callable] = None):
        self.device_name = device_name
        self.port = port
        self.on_peer_found = on_peer_found
        self.zeroconf: Optional[Zeroconf] = None
        self.service_info: Optional[ServiceInfo] = None
        self.browser: Optional[ServiceBrowser] = None
        self._registered_ips: List[str] = []

    def _build_service_info(self, ips: List[str]) -> ServiceInfo:
        service_name = f"{self.device_name}.{SERVICE_TYPE}"
        properties = {
            "version": "1.0",
            "device": self.device_name,
            "os": "Windows 11",
            "port": str(self.port),
            "ips": ",".join(ips),
        }
        addresses = []
        for ip in ips:
            try:
                addresses.append(socket.inet_aton(ip))
            except OSError:
                pass
        if not addresses:
            addresses = [socket.inet_aton("127.0.0.1")]

        return ServiceInfo(
            type_=SERVICE_TYPE,
            name=service_name,
            addresses=addresses,
            port=self.port,
            properties=properties,
            server=f"{socket.gethostname().lower()}.local.",
        )

    def start(self) -> None:
        """Register the local JiffBoltP2P daemon across all LAN interfaces and browse for peers."""
        ips = get_all_lan_ips()
        self._registered_ips = ips
        self.service_info = self._build_service_info(ips)

        try:
            self.zeroconf = Zeroconf(ip_version=IPVersion.V4Only, interfaces=InterfaceChoice.All)
            self.zeroconf.register_service(self.service_info)
            logger.info("Broadcasting JiffBoltP2P mDNS service on %s:%d", ", ".join(ips), self.port)

            # Browse for other JiffBoltP2P/BoltP2P peers
            self.browser = ServiceBrowser(
                self.zeroconf,
                [SERVICE_TYPE, LEGACY_SERVICE_TYPE],
                handlers=[self._on_service_state_change]
            )
        except Exception as e:
            logger.warning("mDNS service registration warning: %s", e)

    def refresh_if_needed(self) -> None:
        """Re-register mDNS if local LAN/hotspot IP addresses changed."""
        current_ips = get_all_lan_ips()
        if current_ips == self._registered_ips:
            return
        logger.info("Network interfaces changed (%s -> %s); refreshing mDNS...", self._registered_ips, current_ips)
        self.stop()
        self.start()

    def _on_service_state_change(self, zeroconf: Zeroconf, service_type: str, name: str, state_change: ServiceStateChange) -> None:
        if state_change is ServiceStateChange.Added:
            info = zeroconf.get_service_info(service_type, name)
            if info and info.addresses:
                peer_ip = socket.inet_ntoa(info.addresses[0])
                peer_name = info.properties.get(b"device", b"Unknown").decode("utf-8", errors="ignore")
                local_ips = get_all_lan_ips()
                if peer_ip not in local_ips or info.port != self.port:
                    logger.info("Discovered JiffBoltP2P peer: %s at %s:%d", peer_name, peer_ip, info.port)
                    if self.on_peer_found:
                        self.on_peer_found(peer_name, peer_ip, info.port)

    def stop(self) -> None:
        """Cleanly unregister mDNS service and close socket."""
        if self.zeroconf and self.service_info:
            try:
                self.zeroconf.unregister_service(self.service_info)
                self.zeroconf.close()
                logger.info("mDNS service stopped.")
            except Exception as e:
                logger.warning("Error stopping Zeroconf: %s", e)
        self.zeroconf = None
