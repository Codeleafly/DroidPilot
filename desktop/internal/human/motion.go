package human

import (
	"encoding/binary"
	"math"
	"math/rand"
	"time"
)

type Vec2 struct {
	X float64
	Y float64
}

func Clamp(v, lo, hi float64) float64 {
	if math.IsNaN(v) || math.IsInf(v, 0) {
		return lo
	}
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

func ClampVec(x, y float64, width, height int) Vec2 {
	maxX := float64(max(0, width-1))
	maxY := float64(max(0, height-1))
	return Vec2{X: Clamp(x, 0, maxX), Y: Clamp(y, 0, maxY)}
}

func EffectiveJitter(human bool, explicit int, defaultHuman int) int {
	if explicit > 0 {
		return min(200, explicit)
	}
	if human {
		return defaultHuman
	}
	return 0
}

func JitterPoint(x, y float64, jitterPx int, width, height int, rng *rand.Rand) Vec2 {
	if jitterPx <= 0 {
		return ClampVec(x, y, width, height)
	}
	if jitterPx > 200 {
		jitterPx = 200
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	dx := (rng.Float64()*2 - 1) * float64(jitterPx)
	dy := (rng.Float64()*2 - 1) * float64(jitterPx)
	return ClampVec(x+dx, y+dy, width, height)
}

func HumanDuration(baseMs int, human bool, rng *rand.Rand) int {
	if baseMs < 1 {
		baseMs = 1
	}
	if baseMs > 60_000 {
		baseMs = 60_000
	}
	if !human {
		return baseMs
	}
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	if baseMs < 200 {
		low := max(25, int(math.Round(float64(baseMs)*0.75)))
		high := min(180, int(math.Round(float64(baseMs)*1.45))+15)
		if high <= low {
			return low
		}
		return low + rng.Intn(high-low+1)
	}
	low := max(100, int(math.Round(float64(baseMs)*0.88)))
	high := min(60_000, int(math.Round(float64(baseMs)*1.15)))
	if high <= low {
		return low
	}
	return low + rng.Intn(high-low+1)
}

func EaseInOutCubic(t float64) float64 {
	if t <= 0 {
		return 0
	}
	if t >= 1 {
		return 1
	}
	if t < 0.5 {
		return 4 * t * t * t
	}
	f := -2*t + 2
	return 1 - (f*f*f)/2
}

func SampleQuadraticBezier(p0, ctrl, p2 Vec2, steps int, width, height int, eased bool) []Vec2 {
	if steps < 2 {
		steps = 2
	}
	if steps > 128 {
		steps = 128
	}
	out := make([]Vec2, 0, steps+1)
	for i := 0; i <= steps; i++ {
		rawT := float64(i) / float64(steps)
		t := rawT
		if eased {
			t = EaseInOutCubic(rawT)
		}
		inv := 1.0 - t
		x := inv*inv*p0.X + 2*inv*t*ctrl.X + t*t*p2.X
		y := inv*inv*p0.Y + 2*inv*t*ctrl.Y + t*t*p2.Y
		out = append(out, ClampVec(x, y, width, height))
	}
	return out
}

func SampleCatmullRom(points []Vec2, samplesPerSeg int, width, height int) []Vec2 {
	if len(points) == 0 {
		return nil
	}
	if len(points) <= 2 {
		out := make([]Vec2, len(points))
		for i, p := range points {
			out[i] = ClampVec(p.X, p.Y, width, height)
		}
		return out
	}
	if samplesPerSeg < 2 {
		samplesPerSeg = 2
	}
	if samplesPerSeg > 32 {
		samplesPerSeg = 32
	}
	out := make([]Vec2, 0, (len(points)-1)*samplesPerSeg+1)
	for i := 0; i < len(points)-1; i++ {
		p0 := points[0]
		if i > 0 {
			p0 = points[i-1]
		}
		p1 := points[i]
		p2 := points[i+1]
		p3 := points[len(points)-1]
		if i+2 < len(points) {
			p3 = points[i+2]
		}
		for s := 0; s < samplesPerSeg; s++ {
			t := float64(s) / float64(samplesPerSeg)
			t2 := t * t
			t3 := t2 * t
			x := 0.5 * ((2 * p1.X) + (-p0.X+p2.X)*t + (2*p0.X-5*p1.X+4*p2.X-p3.X)*t2 + (-p0.X+3*p1.X-3*p2.X+p3.X)*t3)
			y := 0.5 * ((2 * p1.Y) + (-p0.Y+p2.Y)*t + (2*p0.Y-5*p1.Y+4*p2.Y-p3.Y)*t2 + (-p0.Y+3*p1.Y-3*p2.Y+p3.Y)*t3)
			out = append(out, ClampVec(x, y, width, height))
		}
	}
	last := points[len(points)-1]
	out = append(out, ClampVec(last.X, last.Y, width, height))
	return out
}

func ComputeMoveTrajectory(start, end Vec2, curve *int, human bool, width, height int, steps int, rng *rand.Rand) []Vec2 {
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	dx := end.X - start.X
	dy := end.Y - start.Y
	dist := math.Hypot(dx, dy)
	if dist < 1 {
		return []Vec2{ClampVec(end.X, end.Y, width, height)}
	}
	curveOffset := 0.0
	if curve != nil {
		curveOffset = float64(*curve)
	} else if human && dist >= 10 {
		sign := 1.0
		if rng.Intn(2) == 0 {
			sign = -1.0
		}
		mag := Clamp(dist*(0.05+rng.Float64()*0.07), 8, 65)
		curveOffset = sign * mag
	}
	if math.Abs(curveOffset) < 0.5 {
		out := make([]Vec2, 0, steps+1)
		for i := 0; i <= steps; i++ {
			t := float64(i) / float64(steps)
			if human {
				t = EaseInOutCubic(t)
			}
			out = append(out, ClampVec(start.X+dx*t, start.Y+dy*t, width, height))
		}
		return out
	}
	perpX := -dy / dist
	perpY := dx / dist
	tMid := 0.5
	if human {
		tMid = 0.42 + rng.Float64()*0.16
	}
	ctrl := ClampVec(start.X+dx*tMid+perpX*curveOffset, start.Y+dy*tMid+perpY*curveOffset, width, height)
	return SampleQuadraticBezier(start, ctrl, end, steps, width, height, human)
}

func BuildWavHeader(pcmDataLen, sampleRate, channels, bitsPerSample int) []byte {
	byteRate := sampleRate * channels * bitsPerSample / 8
	blockAlign := channels * bitsPerSample / 8
	totalDataLen := pcmDataLen + 36
	h := make([]byte, 44)
	copy(h[0:4], "RIFF")
	binary.LittleEndian.PutUint32(h[4:8], uint32(totalDataLen))
	copy(h[8:12], "WAVE")
	copy(h[12:16], "fmt ")
	binary.LittleEndian.PutUint32(h[16:20], 16)
	binary.LittleEndian.PutUint16(h[20:22], 1)
	binary.LittleEndian.PutUint16(h[22:24], uint16(channels))
	binary.LittleEndian.PutUint32(h[24:28], uint32(sampleRate))
	binary.LittleEndian.PutUint32(h[28:32], uint32(byteRate))
	binary.LittleEndian.PutUint16(h[32:34], uint16(blockAlign))
	binary.LittleEndian.PutUint16(h[34:36], uint16(bitsPerSample))
	copy(h[36:40], "data")
	binary.LittleEndian.PutUint32(h[40:44], uint32(pcmDataLen))
	return h
}

func IsPcm16Silent(pcm []byte) bool {
	if len(pcm) < 2 {
		return true
	}
	for i := 0; i+1 < len(pcm); i += 2 {
		sample := int16(binary.LittleEndian.Uint16(pcm[i : i+2]))
		if sample > 16 || sample < -16 {
			return false
		}
	}
	return true
}
