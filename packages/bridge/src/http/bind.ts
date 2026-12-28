import { BlockList, isIP } from "node:net";
const vpn = new BlockList(),
  lan = new BlockList();
vpn.addSubnet("100.64.0.0", 10);
vpn.addSubnet("fd7a:115c:a1e0::", 48, "ipv6");
lan.addSubnet("10.0.0.0", 8);
lan.addSubnet("172.16.0.0", 12);
lan.addSubnet("192.168.0.0", 16);
lan.addSubnet("fc00::", 7, "ipv6");

export function bindHost(host = "127.0.0.1", allowLan = false) {
  const family = isIP(host) === 6 ? "ipv6" : "ipv4";
  if (host === "127.0.0.1" || host === "::1") return host;
  if (
    !isIP(host) ||
    host.includes("%") ||
    (host.includes(".") && family === "ipv6") ||
    (family === "ipv6" && !/^f[cd]/i.test(host)) ||
    !(vpn.check(host, family) || (allowLan && lan.check(host, family)))
  )
    throw Error("Invalid bind address");
  // listen() also requires the literal address to be assigned locally.
  return host;
}
