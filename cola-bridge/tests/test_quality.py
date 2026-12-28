from app.models import TorrentCandidate
from app.quality import assess_quality, is_likely_music_release, rank_candidates


def test_quality_scoring_prefers_hires_split_flac_over_whole_disc_and_lossy():
    hires_split = assess_quality(
        title="周杰伦 - 叶惠美 [24bit 96kHz FLAC 分轨]",
        seeders=25,
    )
    cd_flac = assess_quality(
        title="周杰伦 - 叶惠美 [FLAC 16bit 44.1kHz 分轨]",
        seeders=25,
    )
    whole_disc = assess_quality(
        title="周杰伦 - 叶惠美 [APE 整轨 CUE]",
        seeders=25,
    )
    mp3 = assess_quality(
        title="周杰伦 - 叶惠美 [MP3 320kbps]",
        seeders=50,
    )
    dead = assess_quality(
        title="周杰伦 - 叶惠美 [24bit 96kHz FLAC 分轨]",
        seeders=0,
    )

    assert hires_split.quality_tier == "hi_res"
    assert hires_split.is_split_tracks is True
    assert whole_disc.is_split_tracks is False
    assert hires_split.score > cd_flac.score > whole_disc.score > mp3.score
    assert cd_flac.score > dead.score


def test_video_filter_excludes_movies_but_keeps_flac():
    assert is_likely_music_release("Jay Chou Concert 2024 2160p BluRay x265") is False
    assert is_likely_music_release("Jay Chou - Fantasy [FLAC 24bit/96kHz]") is True


def test_rank_candidates_marks_top_seeded_candidate_as_recommended():
    c_dead = TorrentCandidate(
        site_id="dic",
        site_name="DIC Music",
        torrent_id="1",
        title="Dead Hi-Res",
        quality_score=1100,
        seeders=0,
    )
    c_good = TorrentCandidate(
        site_id="mteam",
        site_name="M-Team",
        torrent_id="2",
        title="Seeded FLAC",
        quality_score=950,
        seeders=18,
    )
    ranked = rank_candidates([c_dead, c_good])
    assert ranked[0].torrent_id == "2"
    assert ranked[0].is_recommended is True
    assert ranked[1].is_recommended is False
