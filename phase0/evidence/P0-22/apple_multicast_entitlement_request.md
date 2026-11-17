> [!IMPORTANT]
> **DRAFT — NOT SUBMITTED.** No Apple Developer Program membership exists (BLK-03). This text has not
> been filed with Apple, and no response has been received. Annotated 2026-11-16, audit remediation.

# Apple Multicast Networking Entitlement Request Justification

**Entitlement**: `com.apple.developer.networking.multicast`  
**Application Name**: Zinc Cast  
**Target Bundle Identifier**: `com.zinccast.app`  
**Developer Account Status**: BLOCKED (Pending Account Access: BLK-03)  
**Submission Portal**: [Apple Developer Multicast Networking Entitlement Request Form](https://developer.apple.com/contact/request/networking-multicast)  

---

## Form Responses for Owner Submission

### 1. App Name and Bundle ID
- **App Name**: Zinc Cast
- **Bundle ID**: `com.zinccast.app`

### 2. What category best describes your app?
- **Category**: Utilities / Photo & Video / Media Streaming

### 3. Which multicast or broadcast protocols will your app use?
- **Protocols**:
  - **SSDP (Simple Service Discovery Protocol)**: UDP Multicast on IPv4 destination address `239.255.255.250`, destination port `1900`.
  - Used for standard UPnP / DLNA discovery searches (`M-SEARCH * HTTP/1.1`) and listening to device announcement notifications (`NOTIFY * HTTP/1.1`).

### 4. Why does your app need to use multicast or broadcast networking?
> "Zinc Cast is a personal media streaming and casting application designed to discover, connect to, and stream user-selected media directly from iOS devices to smart televisions and UPnP/DLNA MediaRenderer devices (such as LG webOS, Samsung Tizen, Roku, and Android TV) situated on the local home Wi-Fi network.
>
> The UPnP and DLNA standards mandate the use of Simple Service Discovery Protocol (SSDP) over UDP multicast (destination `239.255.255.250:1900`) for discovering rendering devices and advertising services on the local area network. Without multicast transmission and reception capabilities on iOS, the application cannot broadcast M-SEARCH discovery queries to find user television screens on the LAN, nor can it receive unsolicited NOTIFY announcements from newly connected smart TVs.
>
> Multicast networking is used solely while the application is active and the user is on the device discovery screen. The application operates in strict compliance with iOS Local Network privacy requirements and will present standard user permission prompts prior to initiating LAN discovery."

### 5. Does your app communicate with custom hardware accessories or standard consumer devices?
- **Target Hardware**: Standard consumer smart televisions and DLNA media renderers (LG webOS TVs, Samsung Smart TVs, Roku streaming devices, UPnP-compliant A/V receivers).

### 6. Does your app work in the background?
- **Background Networking**: No. SSDP multicast discovery is only executed in the foreground when the user actively searches for playback destinations or opens the device picker dialog. Once a TV destination is established, all media relay and playback control is conducted over standard unicast TCP connections (HTTP and SOAP).

---

## Instructions for Account Owner
1. Sign in to your Apple Developer Account at `developer.apple.com`.
2. Navigate to the entitlement request form at:  
   `https://developer.apple.com/contact/request/networking-multicast`
3. Paste the justification text provided above into the respective form fields.
4. Once Apple approves the entitlement and assigns a reference number, record the confirmation email /
   reference ID in `evidence/P0-22/approval_reference.txt`. **That file does not exist yet — it is to be
   created when a response arrives. Nothing has been filed and nothing has come back.**

