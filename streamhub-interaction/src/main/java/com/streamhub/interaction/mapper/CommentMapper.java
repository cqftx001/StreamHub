package com.streamhub.interaction.mapper;

import com.streamhub.interaction.entity.Comment;
import com.streamhub.interaction.entity.ReplyCount;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;

public interface CommentMapper {
    String COLUMNS = "id, video_id, user_id, root_id, parent_id, reply_to_user_id, content, status, created_at";

    @Insert("""
            INSERT INTO interaction_comment (id, video_id, user_id, root_id, parent_id, reply_to_user_id, content, created_at)
            VALUES (#{id}, #{videoId}, #{userId}, #{rootId}, #{parentId}, #{replyToUserId}, #{content}, #{createdAt})
            """)
    void insert(Comment comment);

    @Select("SELECT " + COLUMNS + " FROM interaction_comment WHERE id = #{id}")
    Comment find(long id);

    /** Serializes a new reply against the deletion of its thread. */
    @Select("SELECT status FROM interaction_comment WHERE id = #{id} FOR SHARE")
    Integer lockThread(long id);

    @Update("UPDATE interaction_comment SET status = 0 WHERE id = #{id} AND status = 1")
    int hide(long id);

    @Update("UPDATE interaction_comment SET status = 0 WHERE root_id = #{root} AND status = 1")
    int hideThread(long root);

    @Select("""
            SELECT\s""" + COLUMNS + """
             FROM interaction_comment
            WHERE video_id = #{video} AND root_id = 0 AND status = 1 AND id < #{before}
            ORDER BY id DESC LIMIT #{limit}
            """)
    List<Comment> topLevel(long video, long before, int limit);

    @Select("""
            SELECT\s""" + COLUMNS + """
             FROM interaction_comment
            WHERE root_id = #{root} AND status = 1 AND id > #{after}
            ORDER BY id LIMIT #{limit}
            """)
    List<Comment> replies(long root, long after, int limit);

    @Select("""
            <script>
            SELECT\s""" + COLUMNS + """
             FROM (
              SELECT c.*, ROW_NUMBER() OVER (PARTITION BY root_id ORDER BY id) AS position
              FROM interaction_comment c WHERE status = 1 AND root_id IN
              <foreach collection="roots" item="r" open="(" separator="," close=")">#{r}</foreach>
            ) ranked WHERE position &lt;= #{perRoot} ORDER BY root_id, id
            </script>
            """)
    List<Comment> firstReplies(Collection<Long> roots, int perRoot);

    @Select("""
            <script>
            SELECT root_id, COUNT(*) AS replies FROM interaction_comment
            WHERE status = 1 AND root_id IN
            <foreach collection="roots" item="r" open="(" separator="," close=")">#{r}</foreach>
            GROUP BY root_id
            </script>
            """)
    List<ReplyCount> replyCounts(Collection<Long> roots);
}
