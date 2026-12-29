package main

import (
	"bufio"
	"bytes"
	"crypto/subtle"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/pion/rtcp"
	"github.com/pion/webrtc/v4"
	"github.com/pion/webrtc/v4/pkg/media"
)

type startupInfo struct {
	Ready     bool   `json:"ready"`
	CtrlPort  int    `json:"ctrlPort"`
	FramePort int    `json:"framePort"`
	Encoder   string `json:"encoder"`
	HW        bool   `json:"hw"`
	FFmpeg    string `json:"ffmpeg"`
	Error     string `json:"error,omitempty"`
}

type signalRequest struct {
	SDP        string `json:"sdp"`
	Type       string `json:"type"`
	MaxBitrate int    `json:"maxBitrate,omitempty"`
	Fps        int    `json:"fps,omitempty"`
}

type signalResponse struct {
	OK      bool   `json:"ok"`
	SDP     string `json:"sdp,omitempty"`
	Type    string `json:"type,omitempty"`
	Encoder string `json:"encoder,omitempty"`
	HW      bool   `json:"hw"`
	Error   string `json:"error,omitempty"`
}

type encoderProfile struct {
	Name string
	HW   bool
	Args func(w, h, fps, bitrateKbps int) []string
}

type sidecar struct {
	token       []byte
	ffmpegPath  string
	encoder     encoderProfile
	stunURLs    []string
	turnURL     string
	turnUser    string
	turnPass    string

	mu             sync.Mutex
	pc             *webrtc.PeerConnection
	videoTrack     *webrtc.TrackLocalStaticSample
	ffCmd          *exec.Cmd
	ffStdin        io.WriteCloser
	ffWidth        int
	ffHeight       int
	ffFps          int
	ffBitrateKbps  int
	lastFrameTime  time.Time
	frameConn      net.Conn
	frameConnWrite sync.Mutex
	peerConnected  atomic.Bool
	needKeyframe   atomic.Bool
	shuttingDown   atomic.Bool
	framesEncoded  atomic.Int64
	bytesEncoded   atomic.Int64
	activeWidth    atomic.Int32
	activeHeight   atomic.Int32
}

func findFFmpeg() string {
	if env := os.Getenv("DKTX_FFMPEG_PATH"); env != "" {
		if st, err := os.Stat(env); err == nil && !st.IsDir() {
			return env
		}
	}
	if exe, err := os.Executable(); err == nil {
		local := filepath.Join(filepath.Dir(exe), "ffmpeg.exe")
		if st, err := os.Stat(local); err == nil && !st.IsDir() {
			return local
		}
	}
	if p, err := exec.LookPath("ffmpeg"); err == nil {
		return p
	}
	// Check common WinGet symlink / package folders
	localApp := os.Getenv("LOCALAPPDATA")
	candidates := []string{
		filepath.Join(localApp, "Microsoft", "WinGet", "Links", "ffmpeg.exe"),
		`C:\ffmpeg\bin\ffmpeg.exe`,
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	if matches, err := filepath.Glob(filepath.Join(localApp, "Microsoft", "WinGet", "Packages", "Gyan.FFmpeg*", "*", "bin", "ffmpeg.exe")); err == nil && len(matches) > 0 {
		return matches[0]
	}
	return ""
}

func encoderCandidates() []encoderProfile {
	return []encoderProfile{
		{
			Name: "h264_nvenc",
			HW:   true,
			Args: func(w, h, fps, br int) []string {
				return []string{
					"-c:v", "h264_nvenc", "-preset", "p1", "-tune", "ull",
					"-profile:v", "baseline", "-bf", "0", "-rc", "cbr",
					"-b:v", fmt.Sprintf("%dk", br),
					"-maxrate", fmt.Sprintf("%dk", br*3/2),
					"-bufsize", fmt.Sprintf("%dk", br/2),
					"-g", strconv.Itoa(fps * 2),
					"-forced-idr", "1", "-repeat_headers", "1",
					"-pix_fmt", "yuv420p",
				}
			},
		},
		{
			Name: "h264_mf",
			HW:   true,
			Args: func(w, h, fps, br int) []string {
				return []string{
					"-c:v", "h264_mf", "-rate_control", "cbr",
					"-quality", "95",
					"-b:v", fmt.Sprintf("%dk", br),
					"-g", strconv.Itoa(fps * 2),
					"-pix_fmt", "nv12",
				}
			},
		},
		{
			Name: "h264_qsv",
			HW:   true,
			Args: func(w, h, fps, br int) []string {
				return []string{
					"-c:v", "h264_qsv", "-preset", "veryfast",
					"-profile:v", "baseline", "-bf", "0", "-async_depth", "1",
					"-b:v", fmt.Sprintf("%dk", br),
					"-maxrate", fmt.Sprintf("%dk", br*3/2),
					"-bufsize", fmt.Sprintf("%dk", br/2),
					"-g", strconv.Itoa(fps * 2),
					"-idr_interval", "0", "-aud", "1",
					"-pix_fmt", "nv12",
				}
			},
		},
		{
			Name: "h264_amf",
			HW:   true,
			Args: func(w, h, fps, br int) []string {
				return []string{
					"-c:v", "h264_amf", "-usage", "ultralowlatency",
					"-profile:v", "baseline", "-bf", "0", "-rc", "cbr",
					"-b:v", fmt.Sprintf("%dk", br),
					"-maxrate", fmt.Sprintf("%dk", br*3/2),
					"-bufsize", fmt.Sprintf("%dk", br/2),
					"-g", strconv.Itoa(fps * 2),
					"-header_insertion_mode", "idr",
					"-pix_fmt", "nv12",
				}
			},
		},
		{
			Name: "libx264",
			HW:   false,
			Args: func(w, h, fps, br int) []string {
				return []string{
					"-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
					"-profile:v", "baseline", "-bf", "0",
					"-b:v", fmt.Sprintf("%dk", br),
					"-maxrate", fmt.Sprintf("%dk", br*3/2),
					"-bufsize", fmt.Sprintf("%dk", br/2),
					"-g", strconv.Itoa(fps * 2),
					"-x264-params", "repeat-headers=1:annexb=1:aud=1:sliced-threads=0:rc-lookahead=0:sync-lookahead=0",
					"-pix_fmt", "yuv420p",
				}
			},
		},
	}
}

func probeBestEncoder(ffmpegPath string) (encoderProfile, bool) {
	if ffmpegPath == "" {
		return encoderProfile{}, false
	}
	forced := strings.TrimSpace(os.Getenv("DKTX_ENCODER"))
	cands := encoderCandidates()
	for _, c := range cands {
		if forced != "" && !strings.EqualFold(c.Name, forced) {
			continue
		}
		args := []string{
			"-hide_banner", "-loglevel", "error",
			"-f", "lavfi", "-i", "color=c=black:s=256x256:r=30",
			"-frames:v", "1",
		}
		args = append(args, c.Args(256, 256, 30, 1000)...)
		args = append(args, "-f", "h264", "-")
		cmd := exec.Command(ffmpegPath, args...)
		hideConsoleWindow(cmd)
		out, err := cmd.Output()
		if err == nil && len(out) > 8 {
			return c, true
		}
	}
	return encoderProfile{}, false
}

func hideConsoleWindow(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{
		HideWindow:    true,
		CreationFlags: 0x08000000, // CREATE_NO_WINDOW
	}
}

func (s *sidecar) sendEventToJava(payload []byte) {
	s.frameConnWrite.Lock()
	defer s.frameConnWrite.Unlock()
	if s.frameConn == nil {
		return
	}
	var hdr [4]byte
	binary.BigEndian.PutUint32(hdr[:], uint32(len(payload)))
	_ = s.frameConn.SetWriteDeadline(time.Now().Add(250 * time.Millisecond))
	if _, err := s.frameConn.Write(hdr[:]); err != nil {
		return
	}
	_, _ = s.frameConn.Write(payload)
}

func (s *sidecar) notifyState(state string) {
	b, _ := json.Marshal(map[string]any{
		"type":    "__webrtc_state",
		"state":   state,
		"encoder": s.encoder.Name,
		"hw":      s.encoder.HW,
		"frames":  s.framesEncoded.Load(),
		"bytes":   s.bytesEncoded.Load(),
	})
	s.sendEventToJava(b)
}

func (s *sidecar) stopFFmpegLocked() {
	if s.ffStdin != nil {
		_ = s.ffStdin.Close()
		s.ffStdin = nil
	}
	if s.ffCmd != nil && s.ffCmd.Process != nil {
		_ = s.ffCmd.Process.Kill()
		_, _ = s.ffCmd.Process.Wait()
	}
	s.ffCmd = nil
	s.ffWidth = 0
	s.ffHeight = 0
}

func (s *sidecar) ensureFFmpegLocked(w, h, fps, bitrateKbps int) error {
	w &^= 1
	h &^= 1
	if w < 64 || h < 64 {
		return errors.New("invalid frame size")
	}
	if fps < 15 {
		fps = 15
	} else if fps > 60 {
		fps = 60
	}
	if bitrateKbps < 300 {
		bitrateKbps = 2500
	}
	if s.ffCmd != nil && s.ffStdin != nil && s.ffWidth == w && s.ffHeight == h && s.ffFps == fps {
		return nil
	}
	s.stopFFmpegLocked()

	args := []string{
		"-hide_banner", "-loglevel", "error",
		"-fflags", "nobuffer",
		"-flags", "low_delay",
		"-f", "rawvideo",
		"-pix_fmt", "nv12",
		"-s", fmt.Sprintf("%dx%d", w, h),
		"-r", strconv.Itoa(fps),
		"-i", "pipe:0",
		"-an",
	}
	args = append(args, s.encoder.Args(w, h, fps, bitrateKbps)...)
	args = append(args, "-f", "h264", "pipe:1")

	cmd := exec.Command(s.ffmpegPath, args...)
	hideConsoleWindow(cmd)
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		_ = stdin.Close()
		return err
	}
	cmd.Stderr = io.Discard

	if err := cmd.Start(); err != nil {
		_ = stdin.Close()
		return err
	}
	s.ffCmd = cmd
	s.ffStdin = stdin
	s.ffWidth = w
	s.ffHeight = h
	s.ffFps = fps
	s.ffBitrateKbps = bitrateKbps
	s.activeWidth.Store(int32(w))
	s.activeHeight.Store(int32(h))

	track := s.videoTrack
	frameDur := time.Second / time.Duration(fps)
	go s.readH264StreamAndPublish(stdout, track, frameDur)
	return nil
}

// Reads Annex-B H.264 stream from FFmpeg stdout, groups SPS/PPS/IDR or slice NALs per access unit,
// and publishes each access unit immediately to WebRTC TrackLocalStaticSample.
func (s *sidecar) readH264StreamAndPublish(r io.Reader, track *webrtc.TrackLocalStaticSample, frameDur time.Duration) {
	br := bufio.NewReaderSize(r, 256*1024)
	var acc bytes.Buffer
	var spsBuf []byte
	var ppsBuf []byte
	hasVCL := false

	flushAU := func() {
		if acc.Len() == 0 || !hasVCL {
			return
		}
		data := make([]byte, acc.Len())
		copy(data, acc.Bytes())
		acc.Reset()
		hasVCL = false

		if track != nil && s.peerConnected.Load() {
			err := track.WriteSample(media.Sample{
				Data:     data,
				Duration: frameDur,
			})
			if err == nil {
				s.framesEncoded.Add(1)
				s.bytesEncoded.Add(int64(len(data)))
			}
		}
	}

	var raw []byte
	tmp := make([]byte, 64*1024)
	for {
		n, err := br.Read(tmp)
		if n > 0 {
			raw = append(raw, tmp[:n]...)
			for {
				nal, rest, ok := extractNextAnnexBNal(raw)
				if !ok {
					break
				}
				raw = rest
				if len(nal) == 0 {
					continue
				}
				nalType := nal[0] & 0x1F
				switch nalType {
				case 9: // AUD -> marks start of new Access Unit
					flushAU()
				case 7: // SPS
					if hasVCL {
						flushAU()
					}
					spsBuf = append([]byte(nil), nal...)
					acc.Write([]byte{0, 0, 0, 1})
					acc.Write(nal)
				case 8: // PPS
					ppsBuf = append([]byte(nil), nal...)
					acc.Write([]byte{0, 0, 0, 1})
					acc.Write(nal)
				case 5: // IDR slice (keyframe)
					if hasVCL {
						flushAU()
					}
					if acc.Len() == 0 && len(spsBuf) > 0 && len(ppsBuf) > 0 {
						acc.Write([]byte{0, 0, 0, 1})
						acc.Write(spsBuf)
						acc.Write([]byte{0, 0, 0, 1})
						acc.Write(ppsBuf)
					}
					acc.Write([]byte{0, 0, 0, 1})
					acc.Write(nal)
					hasVCL = true
				case 1: // non-IDR slice (P-frame)
					if hasVCL {
						flushAU()
					}
					acc.Write([]byte{0, 0, 0, 1})
					acc.Write(nal)
					hasVCL = true
				default:
					if nalType == 6 { // SEI
						if hasVCL {
							flushAU()
						}
						acc.Write([]byte{0, 0, 0, 1})
						acc.Write(nal)
					}
				}
			}
		}
		if err != nil {
			flushAU()
			return
		}
	}
}

func findStartCode(buf []byte, from int) (idx int, codeLen int) {
	n := len(buf)
	for i := from; i+3 < n; i++ {
		if buf[i] == 0 && buf[i+1] == 0 {
			if buf[i+2] == 1 {
				return i, 3
			}
			if buf[i+2] == 0 && i+3 < n && buf[i+3] == 1 {
				return i, 4
			}
		}
	}
	return -1, 0
}

func extractNextAnnexBNal(raw []byte) (nal []byte, rest []byte, ok bool) {
	start, startLen := findStartCode(raw, 0)
	if start < 0 {
		return nil, raw, false
	}
	nalStart := start + startLen
	next, _ := findStartCode(raw, nalStart)
	if next < 0 {
		// Wait for next start code so NAL isn't truncated
		if start > 0 {
			return nil, raw[start:], false
		}
		return nil, raw, false
	}
	return raw[nalStart:next], raw[next:], true
}

func (s *sidecar) serveFrameLoop(ln net.Listener) {
	for !s.shuttingDown.Load() {
		conn, err := ln.Accept()
		if err != nil {
			if s.shuttingDown.Load() {
				return
			}
			continue
		}
		go s.handleFrameConn(conn)
	}
}

func (s *sidecar) handleFrameConn(conn net.Conn) {
	defer func() {
		s.frameConnWrite.Lock()
		if s.frameConn == conn {
			s.frameConn = nil
		}
		s.frameConnWrite.Unlock()
		_ = conn.Close()
		s.mu.Lock()
		s.stopFFmpegLocked()
		s.mu.Unlock()
	}()

	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	tokBuf := make([]byte, len(s.token))
	if _, err := io.ReadFull(conn, tokBuf); err != nil {
		return
	}
	if subtle.ConstantTimeCompare(tokBuf, s.token) != 1 {
		return
	}
	_ = conn.SetReadDeadline(time.Time{})

	s.frameConnWrite.Lock()
	if s.frameConn != nil {
		_ = s.frameConn.Close()
	}
	s.frameConn = conn
	s.frameConnWrite.Unlock()

	if tc, ok := conn.(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
		_ = tc.SetReadBuffer(8 * 1024 * 1024)
	}

	var hdr [16]byte // width(4), height(4), fps(4), len(4)
	var frameBuf []byte
	for !s.shuttingDown.Load() {
		if _, err := io.ReadFull(conn, hdr[:]); err != nil {
			return
		}
		w := int(binary.BigEndian.Uint32(hdr[0:4]))
		h := int(binary.BigEndian.Uint32(hdr[4:8]))
		fps := int(binary.BigEndian.Uint32(hdr[8:12]))
		payLen := int(binary.BigEndian.Uint32(hdr[12:16]))
		if payLen <= 0 || payLen > 32*1024*1024 {
			return
		}
		if cap(frameBuf) < payLen {
			frameBuf = make([]byte, payLen)
		}
		data := frameBuf[:payLen]
		if _, err := io.ReadFull(conn, data); err != nil {
			return
		}
		if !s.peerConnected.Load() {
			continue
		}

		// Force fresh FFmpeg restart (instant IDR keyframe) when browser asks for PLI
		if s.needKeyframe.Swap(false) && s.framesEncoded.Load() > 0 {
			// Only force-restart for codecs that don't expose runtime IDR trigger; wait gently for normal GOP if frequent
		}

		s.mu.Lock()
		err := s.ensureFFmpegLocked(w, h, fps, s.ffBitrateKbps)
		var stdin io.WriteCloser
		if err == nil {
			stdin = s.ffStdin
		}
		s.mu.Unlock()
		if err != nil || stdin == nil {
			continue
		}

		evenW := w &^ 1
		evenH := h &^ 1
		expected := (evenW * evenH * 3) / 2
		if len(data) == expected {
			if _, err := stdin.Write(data); err != nil {
				s.mu.Lock()
				s.stopFFmpegLocked()
				s.mu.Unlock()
			}
		}
	}
}

func (s *sidecar) checkAuth(w http.ResponseWriter, r *http.Request) bool {
	got := []byte(r.Header.Get("X-DKTX-Token"))
	if len(got) != len(s.token) || subtle.ConstantTimeCompare(got, s.token) != 1 {
		http.Error(w, "forbidden", http.StatusForbidden)
		return false
	}
	return true
}

func (s *sidecar) handleHealth(w http.ResponseWriter, r *http.Request) {
	if !s.checkAuth(w, r) {
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{
		"ok":        s.encoder.Name != "",
		"encoder":   s.encoder.Name,
		"hw":        s.encoder.HW,
		"connected": s.peerConnected.Load(),
		"frames":    s.framesEncoded.Load(),
		"bytes":     s.bytesEncoded.Load(),
		"width":     s.activeWidth.Load(),
		"height":    s.activeHeight.Load(),
	})
}

func (s *sidecar) closePeerLocked() {
	s.peerConnected.Store(false)
	s.stopFFmpegLocked()
	if s.pc != nil {
		_ = s.pc.Close()
		s.pc = nil
	}
	s.videoTrack = nil
}

func (s *sidecar) handleSignal(w http.ResponseWriter, r *http.Request) {
	if !s.checkAuth(w, r) {
		return
	}
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req signalRequest
	if err := json.NewDecoder(io.LimitReader(r.Body, 512*1024)).Decode(&req); err != nil {
		writeSignalJSON(w, http.StatusBadRequest, signalResponse{OK: false, Error: "JSON không hợp lệ"})
		return
	}
	if s.encoder.Name == "" {
		writeSignalJSON(w, http.StatusServiceUnavailable, signalResponse{OK: false, Error: "Không tìm thấy FFmpeg H.264"})
		return
	}

	iceServers := []webrtc.ICEServer{{URLs: s.stunURLs}}
	if s.turnURL != "" {
		iceServers = append(iceServers, webrtc.ICEServer{
			URLs:           []string{s.turnURL},
			Username:       s.turnUser,
			Credential:     s.turnPass,
			CredentialType: webrtc.ICECredentialTypePassword,
		})
	}

	m := &webrtc.MediaEngine{}
	if err := m.RegisterCodec(webrtc.RTPCodecParameters{
		RTPCodecCapability: webrtc.RTPCodecCapability{
			MimeType:    webrtc.MimeTypeH264,
			ClockRate:   90000,
			SDPFmtpLine: "level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f",
		},
		PayloadType: 96,
	}, webrtc.RTPCodecTypeVideo); err != nil {
		writeSignalJSON(w, http.StatusInternalServerError, signalResponse{OK: false, Error: err.Error()})
		return
	}
	api := webrtc.NewAPI(webrtc.WithMediaEngine(m))

	pc, err := api.NewPeerConnection(webrtc.Configuration{ICEServers: iceServers})
	if err != nil {
		writeSignalJSON(w, http.StatusInternalServerError, signalResponse{OK: false, Error: err.Error()})
		return
	}

	track, err := webrtc.NewTrackLocalStaticSample(
		webrtc.RTPCodecCapability{
			MimeType:    webrtc.MimeTypeH264,
			ClockRate:   90000,
			SDPFmtpLine: "level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f",
		},
		"video", "dieukhientuxa-screen",
	)
	if err != nil {
		_ = pc.Close()
		writeSignalJSON(w, http.StatusInternalServerError, signalResponse{OK: false, Error: err.Error()})
		return
	}
	sender, err := pc.AddTrack(track)
	if err != nil {
		_ = pc.Close()
		writeSignalJSON(w, http.StatusInternalServerError, signalResponse{OK: false, Error: err.Error()})
		return
	}

	// Read RTCP packets to react to browser PLI/FIR keyframe requests
	go func() {
		buf := make([]byte, 1500)
		for {
			n, _, rErr := sender.Read(buf)
			if rErr != nil {
				return
			}
			pkts, uErr := rtcp.Unmarshal(buf[:n])
			if uErr != nil {
				continue
			}
			for _, pkt := range pkts {
				switch pkt.(type) {
				case *rtcp.PictureLossIndication, *rtcp.FullIntraRequest:
					s.needKeyframe.Store(true)
				}
			}
		}
	}()

	pc.OnDataChannel(func(dc *webrtc.DataChannel) {
		dc.OnMessage(func(msg webrtc.DataChannelMessage) {
			if len(msg.Data) > 0 && len(msg.Data) <= 65536 {
				s.sendEventToJava(msg.Data)
			}
		})
	})

	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		switch state {
		case webrtc.PeerConnectionStateConnected:
			s.peerConnected.Store(true)
			s.framesEncoded.Store(0)
			s.bytesEncoded.Store(0)
			s.notifyState("connected")
		case webrtc.PeerConnectionStateFailed, webrtc.PeerConnectionStateClosed, webrtc.PeerConnectionStateDisconnected:
			s.mu.Lock()
			isCurrent := (s.pc == pc)
			if isCurrent && state != webrtc.PeerConnectionStateDisconnected {
				s.closePeerLocked()
			} else if isCurrent {
				s.peerConnected.Store(false)
			}
			s.mu.Unlock()
			s.notifyState(state.String())
		}
	})

	offer := webrtc.SessionDescription{Type: webrtc.SDPTypeOffer, SDP: req.SDP}
	if err := pc.SetRemoteDescription(offer); err != nil {
		_ = pc.Close()
		writeSignalJSON(w, http.StatusBadRequest, signalResponse{OK: false, Error: "SDP offer không hợp lệ: " + err.Error()})
		return
	}
	answer, err := pc.CreateAnswer(nil)
	if err != nil {
		_ = pc.Close()
		writeSignalJSON(w, http.StatusInternalServerError, signalResponse{OK: false, Error: err.Error()})
		return
	}
	gatherComplete := webrtc.GatheringCompletePromise(pc)
	if err := pc.SetLocalDescription(answer); err != nil {
		_ = pc.Close()
		writeSignalJSON(w, http.StatusInternalServerError, signalResponse{OK: false, Error: err.Error()})
		return
	}
	// Vanilla ICE: wait up to 3.5s so single HTTP POST works cleanly through tunnels/NAT
	select {
	case <-gatherComplete:
	case <-time.After(3500 * time.Millisecond):
	}

	bitrate := req.MaxBitrate
	if bitrate <= 0 {
		bitrate = 6000
	}
	s.mu.Lock()
	s.closePeerLocked()
	s.pc = pc
	s.videoTrack = track
	s.ffBitrateKbps = bitrate
	s.mu.Unlock()

	localDesc := pc.LocalDescription()
	writeSignalJSON(w, http.StatusOK, signalResponse{
		OK:      true,
		SDP:     localDesc.SDP,
		Type:    localDesc.Type.String(),
		Encoder: s.encoder.Name,
		HW:      s.encoder.HW,
	})
}

func (s *sidecar) handleClosePeer(w http.ResponseWriter, r *http.Request) {
	if !s.checkAuth(w, r) {
		return
	}
	s.mu.Lock()
	s.closePeerLocked()
	s.mu.Unlock()
	s.notifyState("closed")
	w.Header().Set("Content-Type", "application/json")
	_, _ = w.Write([]byte(`{"ok":true}`))
}

func (s *sidecar) handleShutdown(w http.ResponseWriter, r *http.Request) {
	if !s.checkAuth(w, r) {
		return
	}
	s.shuttingDown.Store(true)
	w.Header().Set("Content-Type", "application/json")
	_, _ = w.Write([]byte(`{"ok":true}`))
	go func() {
		time.Sleep(80 * time.Millisecond)
		s.mu.Lock()
		s.closePeerLocked()
		s.mu.Unlock()
		os.Exit(0)
	}()
}

func writeSignalJSON(w http.ResponseWriter, status int, resp signalResponse) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(resp)
}

func main() {
	token := strings.TrimSpace(os.Getenv("DKTX_SIDECAR_TOKEN"))
	if len(token) < 16 {
		_ = json.NewEncoder(os.Stdout).Encode(startupInfo{Ready: false, Error: "missing DKTX_SIDECAR_TOKEN"})
		os.Exit(2)
	}
	ffPath := findFFmpeg()
	enc, ok := probeBestEncoder(ffPath)

	stunEnv := strings.TrimSpace(os.Getenv("DKTX_STUN_URLS"))
	stuns := []string{"stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"}
	if stunEnv != "" {
		stuns = strings.Split(stunEnv, ",")
	}

	s := &sidecar{
		token:         []byte(token),
		ffmpegPath:    ffPath,
		encoder:       enc,
		stunURLs:      stuns,
		turnURL:       strings.TrimSpace(os.Getenv("DKTX_TURN_URL")),
		turnUser:      strings.TrimSpace(os.Getenv("DKTX_TURN_USER")),
		turnPass:      strings.TrimSpace(os.Getenv("DKTX_TURN_PASS")),
		ffBitrateKbps: 2500,
	}

	ctrlLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		_ = json.NewEncoder(os.Stdout).Encode(startupInfo{Ready: false, Error: err.Error()})
		os.Exit(1)
	}
	frameLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		_ = ctrlLn.Close()
		_ = json.NewEncoder(os.Stdout).Encode(startupInfo{Ready: false, Error: err.Error()})
		os.Exit(1)
	}

	go s.serveFrameLoop(frameLn)

	mux := http.NewServeMux()
	mux.HandleFunc("/health", s.handleHealth)
	mux.HandleFunc("/signal", s.handleSignal)
	mux.HandleFunc("/close-peer", s.handleClosePeer)
	mux.HandleFunc("/shutdown", s.handleShutdown)

	srv := &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go func() {
		_ = srv.Serve(ctrlLn)
	}()

	info := startupInfo{
		Ready:     ok,
		CtrlPort:  ctrlLn.Addr().(*net.TCPAddr).Port,
		FramePort: frameLn.Addr().(*net.TCPAddr).Port,
		Encoder:   enc.Name,
		HW:        enc.HW,
		FFmpeg:    ffPath,
	}
	if !ok {
		info.Error = "ffmpeg or h264 encoder unavailable"
	}
	_ = json.NewEncoder(os.Stdout).Encode(info)

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	<-sigCh
	s.shuttingDown.Store(true)
	s.mu.Lock()
	s.closePeerLocked()
	s.mu.Unlock()
	_ = ctrlLn.Close()
	_ = frameLn.Close()
}
