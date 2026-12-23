import { Link } from 'react-router';
import { feed } from '../api/endpoints';
import { VideoGrid } from '../components/VideoGrid';

export function FollowingPage() {
  return (
    <div className="page">
      <h1>关注</h1>
      <VideoGrid fetchPage={feed.following} showAuthor
                 empty={<p>关注的人还没有作品。去<Link to="/">推荐</Link>里找几个喜欢的作者。</p>} />
    </div>
  );
}
