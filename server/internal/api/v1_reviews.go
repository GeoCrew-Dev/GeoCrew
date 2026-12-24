package api

import (
	"context"
	"encoding/json"
	"net/http"
	"strconv"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Reviews (protocol v1 section 15): the layers under review, passing and
// returning rows, and telling everyone on the realtime channel (15.4).

const liveReviewsChanged = "reviews_changed"

func (s *Server) v1ReviewRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}"
	mux.Handle("GET "+ws+"/reviews", s.v1Auth(s.v1Reviews))
	mux.Handle("POST "+ws+"/reviews", s.v1Auth(s.v1Review))
	mux.Handle("PUT "+ws+"/reviews/layers/{layer}", s.v1Auth(s.v1SetReviewLayer))
}

func (s *Server) v1Reviews(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	var after, limit int64
	for _, p := range []struct {
		name     string
		to       *int64
		min, max int64
	}{{"after", &after, 0, 1<<63 - 1}, {"limit", &limit, 1, v1.MaxReviewsPage}} {
		if v := q.Get(p.name); v != "" {
			x, err := strconv.ParseInt(v, 10, 64)
			if err != nil || x < p.min || x > p.max {
				writeErr(w, http.StatusBadRequest, "invalid", p.name+" must be a whole number in range")
				return
			}
			*p.to = x
		}
	}
	page, err := s.V1.Reviews(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, after, int(limit))
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"layers": page.Layers, "reviews": page.Reviews, "seq": page.Seq, "more": page.More})
}

func (s *Server) v1Review(w http.ResponseWriter, r *http.Request) {
	var req struct {
		State   string         `json:"state"`
		Note    string         `json:"note"`
		BaseSeq *int64         `json:"base_seq"`
		Rows    []v1.ReviewRow `json:"rows"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.BaseSeq == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "base_seq is required")
		return
	}
	ws := r.PathValue("ws")
	reviews, refused, err := s.V1.Review(r.Context(), ws, v1Who(r).Member.ID, v1.ReviewInput{State: req.State, Note: req.Note, BaseSeq: *req.BaseSeq, Rows: req.Rows})
	if err != nil {
		s.v1Refused(w, r, err, perm.Review)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"reviews": reviews, "refused": refused, "seq": s.v1ReviewsChanged(r.Context(), ws)})
}

func (s *Server) v1SetReviewLayer(w http.ResponseWriter, r *http.Request) {
	var req struct {
		On *bool `json:"on"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.On == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "on is required")
		return
	}
	ws := r.PathValue("ws")
	layers, err := s.V1.SetReviewLayer(r.Context(), ws, v1Who(r).Member.ID, r.PathValue("layer"), *req.On)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	s.v1ReviewsChanged(r.Context(), ws)
	writeJSON(w, http.StatusOK, map[string]any{"layers": layers})
}

// v1ReviewsChanged tells the connected members to read reviews again when
// there is something newer than they were last told of: someone reviewed, or
// a change to a row made it pending again. Returns the latest seq. A failure
// is only logged: clients read them on connecting too.
func (s *Server) v1ReviewsChanged(ctx context.Context, ws string) int64 {
	seq, err := s.V1.ReviewSeq(context.WithoutCancel(ctx), ws)
	if err != nil {
		s.logger().Warn("realtime: review seq", "err", err)
		return 0
	}
	if told, _ := s.reviewsTold.Swap(ws, seq); told != seq && seq > 0 {
		b, _ := json.Marshal(map[string]any{"type": liveReviewsChanged, "seq": seq})
		s.Live.Broadcast(ws, b)
	}
	return seq
}
