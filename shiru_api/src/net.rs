//! Every request this server makes goes through here: feeds, thumbnails and reader-view
//! pages. Their addresses come from the feeds, so they're not to be trusted. An article
//! link (or a redirect from it) could point at the Pi itself, the home network or the
//! tailnet, and the reader view would then show what's there. So:
//!
//! - only http(s) on the usual ports, and only public internet addresses: checked for
//!   an IP written in the URL, for every address a name resolves to (only public ones
//!   are connected to), and again at every redirect
//! - at most 5 redirects, 10 s per request
//! - downloads are read up to a size limit, and stop there (after unpacking, so a small
//!   compressed "bomb" can't get past it)
//!
//! And to look like the browser a site expects (a missing detail is what bot filters
//! look for): compressed answers are asked for (gzip, brotli, zstd; also 3 to 5 times
//! less to download), and cookies a site sets are sent back to that site, in memory only.

use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context, bail};
use reqwest::dns::{Addrs, Name, Resolve, Resolving};
use reqwest::{Client, Response, Url, redirect};

pub fn client() -> anyhow::Result<Client> {
    Ok(Client::builder()
        .user_agent("rss-reader/0.1")
        .timeout(Duration::from_secs(10))
        .connect_timeout(Duration::from_secs(5))
        .redirect(redirect::Policy::custom(|attempt| {
            if attempt.previous().len() >= 5 {
                attempt.error("more than 5 redirects")
            } else if let Err(e) = check_url(attempt.url()) {
                attempt.error(e)
            } else {
                attempt.follow()
            }
        }))
        .dns_resolver(Arc::new(PublicOnly))
        .cookie_store(true)
        // No proxy from the environment: every connection goes where the checks allowed
        .no_proxy()
        .build()?)
}

/// GET `url` after checking it (redirects are checked by the client)
pub fn get(client: &Client, url: &str) -> anyhow::Result<reqwest::RequestBuilder> {
    let parsed = Url::parse(url).context("not a valid address")?;
    check_url(&parsed)?;
    Ok(client.get(parsed))
}

/// The body, refused as soon as it grows past `max` bytes (whatever the server claims)
pub async fn read_limited(mut response: Response, max: usize) -> anyhow::Result<Vec<u8>> {
    if response.content_length().is_some_and(|len| len > max as u64) {
        bail!("larger than {} MB", max / 1024 / 1024);
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await? {
        body.extend_from_slice(&chunk);
        if body.len() > max {
            bail!("larger than {} MB", max / 1024 / 1024);
        }
    }
    Ok(body)
}

/// http or https, on its usual port, and no non-public IP written in the address
fn check_url(url: &Url) -> anyhow::Result<()> {
    if !matches!(url.scheme(), "http" | "https") {
        bail!("only http and https addresses are fetched");
    }
    if url.port().is_some_and(|port| port != 80 && port != 443) {
        bail!("only the usual web ports (80, 443) are fetched");
    }
    let ip = match url.host() {
        Some(url::Host::Ipv4(ip)) => IpAddr::V4(ip),
        Some(url::Host::Ipv6(ip)) => IpAddr::V6(ip),
        Some(url::Host::Domain(_)) => return Ok(()), // checked when it's resolved
        None => bail!("the address has no host"),
    };
    if !is_public(ip) {
        bail!("{ip} is not a public internet address");
    }
    Ok(())
}

/// Resolves names like the system does, but only hands over public addresses
struct PublicOnly;

impl Resolve for PublicOnly {
    fn resolve(&self, name: Name) -> Resolving {
        Box::pin(async move {
            let host = name.as_str().to_owned();
            let public: Vec<SocketAddr> = tokio::net::lookup_host((host.as_str(), 0))
                .await?
                .filter(|addr| is_public(addr.ip()))
                .collect();
            if public.is_empty() {
                return Err(format!("{host} has no public internet address").into());
            }
            Ok(Box::new(public.into_iter()) as Addrs)
        })
    }
}

/// Not loopback, private, link-local, carrier-grade NAT (which is also Tailscale's
/// 100.64.0.0/10), multicast, documentation or otherwise reserved
fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => is_public_v4(ip),
        IpAddr::V6(ip) => {
            // An IPv4 address in IPv6 form (::ffff:10.0.0.1, or NAT64's 64:ff9b::/96)
            if let Some(v4) = ip.to_ipv4_mapped() {
                return is_public_v4(v4);
            }
            let s = ip.segments();
            if s[0] == 0x64 && s[1] == 0xff9b && s[2..6] == [0; 4] {
                return is_public_v4(Ipv4Addr::new((s[6] >> 8) as u8, s[6] as u8, (s[7] >> 8) as u8, s[7] as u8));
            }
            !(ip.is_unspecified()
                || ip.is_loopback()
                || ip.is_multicast()
                || ip.is_unique_local() // fc00::/7, also Tailscale's fd7a:115c:a1e0::/48
                || ip.is_unicast_link_local()
                || s[0] == 0x2001 && s[1] == 0x0db8 // documentation
                || s[0..6] == [0; 6]) // IPv4-compatible (deprecated) and the like
        }
    }
}

fn is_public_v4(ip: Ipv4Addr) -> bool {
    let [a, b, c, _] = ip.octets();
    !(ip.is_unspecified()
        || ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || ip.is_broadcast()
        || ip.is_multicast()
        || ip.is_documentation()
        || a == 0 // "this network"
        || a == 100 && (64..128).contains(&b) // carrier-grade NAT and Tailscale
        || a == 192 && b == 0 && c == 0 // IETF protocol assignments
        || a == 198 && (18..20).contains(&b) // benchmarking
        || a >= 240) // reserved
}

#[cfg(test)]
mod tests {
    use super::testing::{response, serve};
    use super::*;

    fn ok(url: &str) -> bool {
        check_url(&Url::parse(url).unwrap()).is_ok()
    }

    #[test]
    fn only_public_web_addresses_are_allowed() {
        for allowed in [
            "https://www.bbc.co.uk/news/articles/c1",
            "http://vrtnws.be/p.QAbn7Oxj9",
            "https://example.com:443/x",
            "http://93.184.215.14/",
            "https://[2606:2800:21f:cb07:6820:80da:af6b:8b2c]/",
        ] {
            assert!(ok(allowed), "{allowed} should be allowed");
        }
        for refused in [
            "file:///etc/passwd",
            "ftp://example.com/",
            "gopher://example.com/",
            "https://example.com:8445/",  // the Pi's own services
            "http://127.0.0.1/",
            "http://127.1/",              // short form of 127.0.0.1
            "http://2130706433/",         // 127.0.0.1 as a number
            "http://0x7f000001/",
            "http://0.0.0.0/",
            "http://10.0.0.1/",
            "http://172.30.6.1/",         // the Docker network's gateway: the Pi itself
            "http://192.168.1.10/",
            "http://169.254.169.254/",
            "http://100.101.102.103/",    // a tailnet device
            "http://[::1]/",
            "http://[::ffff:192.168.1.1]/",
            "http://[64:ff9b::10.0.0.1]/",
            "http://[fd7a:115c:a1e0::1]/", // tailnet over IPv6
            "http://[fe80::1]/",
        ] {
            assert!(!ok(refused), "{refused} should be refused");
        }
    }

    #[tokio::test]
    async fn names_that_resolve_to_the_pi_or_the_network_are_refused() {
        let error = PublicOnly.resolve("localhost".parse().unwrap()).await.err().unwrap();
        assert!(error.to_string().contains("no public internet address"), "{error}");

        // The same through the client, as every fetch goes: nothing is connected to
        let error = get(&client().unwrap(), "http://localhost/health").unwrap().send().await.unwrap_err();
        assert!(format!("{error:?}").contains("no public internet address"), "{error:?}");
    }

    // These go to 127.0.0.1 with the client directly, past `get`'s address check (which
    // would rightly refuse it); IPs in a URL are never looked up, so the resolver allows it.

    #[tokio::test]
    async fn compressed_answers_are_asked_for_and_unpacked() {
        let page = zstd::encode_all(&b"<p>The whole page</p>"[..], 3).unwrap();
        let (url, server) = serve(vec![response("Content-Encoding: zstd\r\n", &page)]).await;
        let got = client().unwrap().get(&url).send().await.unwrap();
        assert_eq!(read_limited(got, 1024).await.unwrap(), b"<p>The whole page</p>");

        let head = &server.await.unwrap()[0];
        let accepted = head.lines().find(|l| l.starts_with("accept-encoding:")).unwrap_or_default();
        for encoding in ["gzip", "br", "zstd"] {
            assert!(accepted.contains(encoding), "{encoding} missing in {accepted:?}");
        }
    }

    #[tokio::test]
    async fn a_small_compressed_bomb_still_stops_at_the_limit() {
        // 20 MB of zeros packs into a few hundred bytes
        let bomb = zstd::encode_all(&vec![0u8; 20 * 1024 * 1024][..], 19).unwrap();
        assert!(bomb.len() < 10_000);
        let (url, _server) = serve(vec![response("Content-Encoding: zstd\r\n", &bomb)]).await;
        let got = client().unwrap().get(&url).send().await.unwrap();
        let error = read_limited(got, 1024 * 1024).await.unwrap_err();
        assert!(error.to_string().contains("larger than"), "{error}");
    }

    #[tokio::test]
    async fn cookies_a_site_sets_are_sent_back_to_it() {
        let (url, server) = serve(vec![
            response("Set-Cookie: visited=yes; Path=/\r\n", b"first"),
            response("", b"second"),
        ])
        .await;
        let client = client().unwrap();
        client.get(&url).send().await.unwrap().bytes().await.unwrap();
        client.get(&url).send().await.unwrap().bytes().await.unwrap();

        let heads = server.await.unwrap();
        assert!(!heads[0].contains("cookie:"), "nothing to send the first time");
        assert!(heads[1].contains("cookie: visited=yes"), "{}", heads[1]);
    }

    #[test]
    fn public_and_private_addresses_are_told_apart() {
        for public in ["1.1.1.1", "8.8.8.8", "151.101.0.81", "2a04:4e42::81", "2606:4700::6810:84e5"] {
            assert!(is_public(public.parse().unwrap()), "{public} is public");
        }
        for private in ["100.64.0.1", "100.127.255.254", "198.18.0.1", "240.0.0.1", "255.255.255.255", "fc00::1", "ff02::1", "2001:db8::1", "::"] {
            assert!(!is_public(private.parse().unwrap()), "{private} is not public");
        }
    }
}

/// A web server for tests, on 127.0.0.1
#[cfg(test)]
pub mod testing {
    /// A one-shot web server on 127.0.0.1: answers each connection with the next of
    /// `responses`, and hands back the requests it got (lowercased heads)
    pub async fn serve(responses: Vec<Vec<u8>>) -> (String, tokio::task::JoinHandle<Vec<String>>) {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", listener.local_addr().unwrap());
        let server = tokio::spawn(async move {
            let mut heads = Vec::new();
            for response in responses {
                let (mut socket, _) = listener.accept().await.unwrap();
                let mut head = Vec::new();
                let mut byte = [0; 1];
                while !head.ends_with(b"\r\n\r\n") && socket.read(&mut byte).await.unwrap() == 1 {
                    head.push(byte[0]);
                }
                heads.push(String::from_utf8_lossy(&head).to_lowercase());
                socket.write_all(&response).await.unwrap();
            }
            heads
        });
        (url, server)
    }

    pub fn response(extra_headers: &str, body: &[u8]) -> Vec<u8> {
        let mut out = format!(
            "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n{extra_headers}\r\n",
            body.len()
        )
        .into_bytes();
        out.extend_from_slice(body);
        out
    }
}
