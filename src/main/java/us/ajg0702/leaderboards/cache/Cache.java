package us.ajg0702.leaderboards.cache;

import com.google.common.collect.ImmutableMap;
import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.spongepowered.configurate.ConfigurateException;
import us.ajg0702.leaderboards.Debug;
import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.leaderboards.api.events.PreTimedTypeResetEvent;
import us.ajg0702.leaderboards.api.events.UpdatePlayerEvent;
import us.ajg0702.leaderboards.boards.StatEntry;
import us.ajg0702.leaderboards.boards.TimedType;
import us.ajg0702.leaderboards.boards.custom.CustomKeyBoard;
import us.ajg0702.leaderboards.boards.keys.BoardType;
import us.ajg0702.leaderboards.boards.keys.PositionBoardType;
import us.ajg0702.leaderboards.cache.helpers.DbRow;
import us.ajg0702.leaderboards.cache.methods.H2Method;
import us.ajg0702.leaderboards.cache.methods.MysqlMethod;
import us.ajg0702.leaderboards.cache.methods.SqliteMethod;
import us.ajg0702.leaderboards.utils.BoardPlayer;
import us.ajg0702.leaderboards.utils.Partition;
import us.ajg0702.utils.common.ConfigFile;

import java.time.Instant;
import java.sql.*;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;

@SuppressWarnings("FieldCanBeLocal")
public class Cache {
	private String q = "'";

	private final String SELECT_POSITION = "select 'id','value','score_timestamp','namecache','prefixcache','suffixcache','displaynamecache',"+deltaBuilder()+" from '%s' order by '%s' %s, 'score_timestamp' asc, 'id' asc limit 1 offset %d";
	private final String SELECT_PLAYER = "select 'id','value','score_timestamp','namecache','prefixcache','suffixcache','displaynamecache',"+deltaBuilder()+" from '%s' order by '%s' %s, 'score_timestamp' asc, 'id' asc";
	private final String GET_POSITION = "/*%s*/select *,(" +
				"select count(*) + 1 from '%s' as t2 where " +
					"t2.'%s' %s t1.'%s' OR " +
					"(t2.'%s' = t1.'%s' AND (" +
						"t2.'score_timestamp' < t1.'score_timestamp' OR " +
						"(t2.'score_timestamp' = t1.'score_timestamp' AND t2.'id' < t1.'id')" +
					"))" +
			") as position from '%s' as t1 where id = ?";
	private final Map<String, String> CREATE_TABLE = ImmutableMap.of(
			"sqlite", "create table if not exists '%s' (id TEXT PRIMARY KEY, value DECIMAL(65, 5), score_timestamp BIGINT"+columnBuilder("DECIMAL(65, 5)")+", namecache TEXT, prefixcache TEXT, suffixcache TEXT, displaynamecache TEXT)",
			"h2", "create table if not exists '%s' ('id' VARCHAR(255) PRIMARY KEY, 'value' DECIMAL(65, 5), 'score_timestamp' BIGINT"+columnBuilder("DECIMAL(65, 5)")+", 'namecache' VARCHAR(255), 'prefixcache' VARCHAR(1024), 'suffixcache' VARCHAR(1024), 'displaynamecache' VARCHAR(2048))",
			"mysql", "create table if not exists '%s' ('id' VARCHAR(255) PRIMARY KEY, 'value' DECIMAL(65, 5), 'score_timestamp' BIGINT"+columnBuilder("DECIMAL(65, 5)")+", 'namecache' VARCHAR(255), 'prefixcache' VARCHAR(1024), 'suffixcache' VARCHAR(1024), 'displaynamecache' VARCHAR(2048))"
	);
	private static final String CUSTOM_KEY_MEMBERS_TABLE = "custom_key_members";
	private final Map<String, String> CREATE_CUSTOM_KEY_MEMBERS_TABLE = ImmutableMap.of(
			"sqlite", "create table if not exists '%s' (board TEXT, player TEXT, entry_id TEXT, PRIMARY KEY(board, player))",
			"h2", "create table if not exists '%s' ('board' VARCHAR(255), 'player' VARCHAR(36), 'entry_id' VARCHAR(255), PRIMARY KEY('board', 'player'))",
			"mysql", "create table if not exists '%s' ('board' VARCHAR(255), 'player' VARCHAR(36), 'entry_id' VARCHAR(255), PRIMARY KEY('board', 'player'))"
	);
	private final String REMOVE_PLAYER = "delete from '%s' where 'namecache'=?";
	private final String REMOVE_ENTRY = "delete from '%s' where 'id'=?";
	private final String QUERY_CUSTOM_KEY_MEMBER = "select 'entry_id' from '%s' where 'board'=? and 'player'=?";
	private final String UPDATE_CUSTOM_KEY_MEMBER = "update '%s' set 'entry_id'=? where 'board'=? and 'player'=?";
	private final String INSERT_CUSTOM_KEY_MEMBER = "insert into '%s' ('board', 'player', 'entry_id') values (?, ?, ?)";
	private final String REMOVE_CUSTOM_KEY_MEMBER = "delete from '%s' where 'board'=? and 'player'=?";
	private final String REMOVE_CUSTOM_KEY_MEMBERS_BY_ENTRY = "delete from '%s' where 'board'=? and 'entry_id'=?";
	private final String COUNT_CUSTOM_KEY_MEMBERS = "select COUNT(1) from '%s' where 'board'=? and 'entry_id'=?";
	private final Map<String, String> LIST_TABLES = ImmutableMap.of(
			"sqlite", "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%';"
	);
	private final String DROP_TABLE = "drop table '%s';";
	private final String INSERT_PLAYER = "insert into '%s' ('id', 'value', 'score_timestamp', 'namecache', 'prefixcache', 'suffixcache', 'displaynamecache'"+tableBuilder()+") values (?, ?, ?, ?, ?, ?, ?"+qBuilder()+")";
	private final String UPDATE_PLAYER = "update '%s' set 'value'=?, 'score_timestamp'=?, 'namecache'=?, 'prefixcache'=?, 'suffixcache'=?, 'displaynamecache'=?"+updateBuilder()+" where id=?";
	private final String INSERT_OR_UPDATE_PLAYER = "insert into '%s' ('id', 'value', 'score_timestamp', 'namecache', 'prefixcache', 'suffixcache', 'displaynamecache'"+tableBuilder()+") values (?, ?, ?, ?, ?, ?, ?"+qBuilder()+") ON DUPLICATE KEY update 'value'=?, 'score_timestamp'=?, 'namecache'=?, 'prefixcache'=?, 'suffixcache'=?, 'displaynamecache'=?"+updateBuilder();
	private final String INSERT_OR_UPDATE_PLAYER_H2 = "merge into '%s' ('id', 'value', 'score_timestamp', 'namecache', 'prefixcache', 'suffixcache', 'displaynamecache'"+tableBuilder()+") values (?, ?, ?, ?, ?, ?, ?"+qBuilder()+")";
	private final String QUERY_VALUE_AND_SCORE_TIMESTAMP = "select 'value', 'score_timestamp' from '%s' where id=?";
	private final String QUERY_LASTTOTAL = "select '%s' from '%s' where id=?";
	private final String QUERY_LASTRESET = "select '%s' from '%s' limit 1";
	private final String QUERY_IDVALUE = "select id,'value' from '%s'";
	private final String UPDATE_RESET = "update '%s' set '%s'=?, '%s'=?, '%s'=? where id=?";
	private final String QUERY_ALL = "select * from '%s'";
	private final String CREATE_TIMESTAMP_INDEX = "create index '%s_timestamp' on '%s' (%s_timestamp)";
	private final String CREATE_VALUE_INDEX = "create index '%s' on '%s' ('%s')";
	private final String CREATE_RANKING_INDEX = "create index '%s' on '%s' ('%s' %s, 'score_timestamp' asc, 'id' asc)";



	public LeaderboardPlugin getPlugin() {
		return plugin;
	}

	ConfigFile storageConfig;
	final LeaderboardPlugin plugin;
	final CacheMethod method;

	final String tablePrefix;

	List<String> nonExistantBoards = new CopyOnWriteArrayList<>();

	public Cache(LeaderboardPlugin plugin) {
		this.plugin = plugin;

		if(plugin.getDataFolder().mkdirs()) {
			plugin.getLogger().info("Directory created");
		}

		try {
			storageConfig = new ConfigFile(plugin.getDataFolder(), plugin.getLogger(), "cache_storage.yml");
		} catch (ConfigurateException e) {
			plugin.getLogger().log(Level.SEVERE, "Error when loading cache storage config! The plugin may not work properly!", e);
		}

		String methodStr = storageConfig.getString("method");
		if(methodStr.equalsIgnoreCase("mysql")) {
			plugin.getLogger().info("Using MySQL for board cache. ("+methodStr+")");
			method = new MysqlMethod();
			tablePrefix = storageConfig.getString("table_prefix");
			q = "`";
		} else if(methodStr.equalsIgnoreCase("sqlite")) {
			plugin.getLogger().info("Using SQLite for board cache. ("+methodStr+")");
			method = new SqliteMethod();
			tablePrefix = "";
			q = "'";
		} else {
			plugin.getLogger().info("Using H2 flatfile for board cache. ("+methodStr+")");
			method = new H2Method();
			tablePrefix = "";
			q = "`";
		}
		method.init(plugin, storageConfig, this);
		createCustomKeyMembersTable();
	}

	/**
	 * Get a stat. It is recommended you use TopManager#getStat instead of this,
	 * unless it is of absolute importance that you have the most up-to-date information
	 * @param position The position to get
	 * @param board The board
	 * @return The StatEntry representing the position of the board
	 */
	public StatEntry getStat(int position, String board, TimedType type) {
		return getStat(position, board, type, true);
	}

	private StatEntry getStat(int position, String board, TimedType type, boolean retrySchemaUpdate) {
		if(!plugin.getTopManager().boardExists(board)) {
			if(!nonExistantBoards.contains(board)) {
				nonExistantBoards.add(board);
			}
			return StatEntry.boardNotFound(position, board, type);
		}
		if(position <= 0) {
			return StatEntry.error(position, board, type);
		}
		boolean reverse = plugin.getAConfig().getStringList("reverse-sort").contains(board);
		try (Connection conn = method.getConnection()) {
			String sortBy = type == TimedType.ALLTIME ? "value" : type.lowerName() + "_delta";
			try (PreparedStatement ps = conn.prepareStatement(String.format(
					method.formatStatement(SELECT_POSITION),
					tablePrefix+board,
					sortBy,
					reverse ? "asc" : "desc",
					position-1
			))) {
				try (ResultSet r = ps.executeQuery()) {
					return processData(r, sortBy, position, board, type);
				}
			}
		} catch(SQLException e) {
			if(retrySchemaUpdate && isScoreTimestampColumnError(e) && ensureScoreTimestampColumn(board)) {
				return getStat(position, board, type, false);
			}
			plugin.getLogger().log(Level.WARNING, "Unable to get stat of player:", e);
			return StatEntry.error(position, board, type);
		}
	}

	public List<Integer> rolling = new CopyOnWriteArrayList<>();

	private final Map<String, Integer> sortByIndexes = new ConcurrentHashMap<>();
	public StatEntry getStatEntry(OfflinePlayer player, String board, TimedType type) {
		return getStatEntry(player.getUniqueId().toString(), board, type, player.getName());
	}

	public StatEntry getStatEntry(String entryId, String board, TimedType type) {
		return getStatEntry(entryId, board, type, entryId);
	}

	private StatEntry getStatEntry(String entryId, String board, TimedType type, String debugName) {
		return getStatEntry(entryId, board, type, debugName, true);
	}

	private StatEntry getStatEntry(String entryId, String board, TimedType type, String debugName, boolean retrySchemaUpdate) {
		long start = System.currentTimeMillis();
		if(!plugin.getTopManager().boardExists(board)) {
			if(!nonExistantBoards.contains(board)) {
				nonExistantBoards.add(board);
			}
			return StatEntry.boardNotFound(-3, board, type);
		}
		boolean reverse = plugin.getAConfig().getStringList("reverse-sort").contains(board);
		StatEntry r = null;
		try (Connection conn = method.getConnection()) {
			String sortBy = type == TimedType.ALLTIME ? "value" : type.lowerName() + "_delta";
			try (PreparedStatement ps = conn.prepareStatement(String.format(
					method.formatStatement(GET_POSITION),
					board,
					tablePrefix+board,
					sortBy,
					reverse ? "<" : ">",
					sortBy,
					sortBy,
					sortBy,
					tablePrefix+board
			))) {
				ps.setString(1, entryId);

				try (ResultSet rs = ps.executeQuery()) {
					if (!rs.next()) {
						return StatEntry.noData(plugin, -1, board, type);
					}

					String uuidraw = null;
					double value = -1;
					String name = "-Unknown-";
					String displayName = name;
					String prefix = "";
					String suffix = "";
					int position = -1;
					try {
						uuidraw = rs.getString("id");
						name = rs.getString("namecache");
						prefix = rs.getString("prefixcache");
						suffix = rs.getString("suffixcache");
						displayName = rs.getString("displaynamecache");
						position = rs.getInt("position");
						value = rs.getDouble(sortBy);
					} catch(SQLException e) {
						String message = e.getMessage();
						if(message == null || 
								(!message.contains("ResultSet closed") &&
										!message.contains("empty result set") &&
										!message.contains("[2000-")
								)) {
							throw e;
						}
					}
					if(prefix == null) prefix = "";
					if(suffix == null) suffix = "";
					if(displayName == null) displayName = name;
					if(uuidraw != null) {
						r = new StatEntry(position, board, prefix, name, displayName, uuidraw, parseUuid(uuidraw), suffix, value, type);
					}
				}
			}
		} catch (SQLException e) {
			if(retrySchemaUpdate && isScoreTimestampColumnError(e) && ensureScoreTimestampColumn(board)) {
				return getStatEntry(entryId, board, type, debugName, false);
			}
			plugin.getLogger().log(Level.WARNING, "Unable to get position/value of entry " + debugName + ":", e);
			return StatEntry.error(-1, board, type);
		}
		rolling.add((int) (System.currentTimeMillis()-start));
		if(rolling.size() > 50) {
			rolling.remove(0);
		}
		if(r == null) {
			return StatEntry.noData(plugin, -1, board, type);
		}
		return r;
	}

	public int getBoardSize(String board) {
		if(!plugin.getTopManager().boardExists(board)) {
			if(!nonExistantBoards.contains(board)) {
				nonExistantBoards.add(board);
			}
			return -3;
		}

		try (Connection connection = method.getConnection()) {
			try (PreparedStatement ps = connection.prepareStatement(String.format(
					method.formatStatement("select COUNT(1) from '%s'"),
					tablePrefix+board
			))) {
				try (ResultSet rs = ps.executeQuery()) {
					if (!rs.next()) {
						return 0;
					}
					return rs.getInt(1);
				}
			}
		} catch (SQLException e) {
			String message = e.getMessage();
			if(message == null ||
					(!message.contains("ResultSet closed") &&
							!message.contains("empty result set") &&
							!message.contains("[2000-")
			)) {
				plugin.getLogger().log(Level.WARNING, "Unable to get size of board:", e);
				return -1;
			} else {
				return 0;
			}
		}
	}

	public double getTotal(String board, TimedType type) {
		if(!plugin.getTopManager().boardExists(board)) {
			if(!nonExistantBoards.contains(board)) {
				nonExistantBoards.add(board);
			}
			return -3;
		}

		try (Connection connection = method.getConnection()) {
			try (PreparedStatement ps = connection.prepareStatement(String.format(
					method.formatStatement("select SUM(%s) as total from '%s'"),
					type == TimedType.ALLTIME ? "\"value\"" : type.lowerName() + "_delta",
					tablePrefix+board
			))) {
				try (ResultSet rs = ps.executeQuery()) {
					if (!rs.next()) {
						return 0;
					}
					return rs.getDouble(1);
				}
			}
		} catch (SQLException e) {
			String message = e.getMessage();
			if(message == null ||
					(!message.contains("ResultSet closed") &&
							!message.contains("empty result set") &&
							!message.contains("[2000-")
			)) {
				plugin.getLogger().log(Level.WARNING, "Unable to get total of board:", e);
				return -1;
			} else {
				return 0;
			}
		}
	}

	public boolean createBoard(String name) {
		try (Connection conn = method.getConnection()) {
			try (PreparedStatement ps = conn.prepareStatement(method.formatStatement(String.format(
					CREATE_TABLE.get(method.getName()),
					tablePrefix+name
			)))) {
				ps.executeUpdate();
			}

			for (TimedType type : TimedType.values()) {

				String index = type == TimedType.ALLTIME ? "value" : type.lowerName()+"_delta";
				try (PreparedStatement ps = conn.prepareStatement(method.formatStatement(String.format(
						CREATE_VALUE_INDEX,
						index,
						tablePrefix+name,
						index
						)))) {
					ps.executeUpdate();
				} catch(SQLException e) {
					String message = e.getMessage();
					if((message == null || !message.contains("already exists")) && !message.contains("Duplicate key") && e.getErrorCode() != 1061) throw e;
				}
				try {
					createRankingIndexes(conn, tablePrefix+name, index);
				} catch(SQLException e) {
					plugin.getLogger().log(Level.WARNING, "Unable to create optimized ranking index for " + name + ":", e);
				}

				if(type == TimedType.ALLTIME) continue;

				try (PreparedStatement ps = conn.prepareStatement(method.formatStatement(String.format(
						CREATE_TIMESTAMP_INDEX,
						type.lowerName(),
						tablePrefix+name,
						type.lowerName()
				)))) {
					ps.executeUpdate();
				} catch(SQLException e) {
					String message = e.getMessage();
					if((message == null || !message.contains("already exists")) && !message.contains("Duplicate key") ) throw e;
				}
			}

			plugin.getTopManager().fetchBoards();
			plugin.getContextLoader().calculatePotentialContexts();
			nonExistantBoards.remove(name);
			if(!plugin.getTopManager().boardExists(name)) {
				plugin.getLogger().warning("Failed to create board: It wasnt created, but there was no error!");
				return false;
			}
			return true;
		} catch (SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to create board:", e);
			if(e.getCause() != null) {
				plugin.getLogger().log(Level.WARNING, "Cause:", e);
			}
			return false;
		}
	}

	private void createRankingIndexes(Connection conn, String tableName, String index) throws SQLException {
		createRankingIndex(conn, tableName, index, "asc");
		createRankingIndex(conn, tableName, index, "desc");
	}

	private void createRankingIndex(Connection conn, String tableName, String index, String direction) throws SQLException {
		try (PreparedStatement ps = conn.prepareStatement(method.formatStatement(String.format(
				CREATE_RANKING_INDEX,
				rankingIndexName(tableName, index, direction),
				tableName,
				index,
				direction
		)))) {
			ps.executeUpdate();
		} catch(SQLException e) {
			String message = e.getMessage();
			if((message == null || !message.contains("already exists")) && !message.contains("Duplicate key") && e.getErrorCode() != 1061) {
				throw e;
			}
		}
	}

	public static String rankingIndexName(String tableName, String index, String direction) {
		String raw = tableName + "_" + index + "_rank_" + direction;
		String cleaned = raw.replaceAll("[^A-Za-z0-9_]", "_");
		if(cleaned.length() <= 48) return cleaned;
		return cleaned.substring(0, 39) + "_" + Integer.toHexString(cleaned.hashCode());
	}

	private boolean ensureScoreTimestampColumn(String board) {
		try (Connection conn = method.getConnection()) {
			ensureScoreTimestampColumn(conn, board);
			return true;
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to repair score_timestamp column for " + board + ":", e);
			return false;
		}
	}

	private void ensureScoreTimestampColumn(Connection conn, String board) throws SQLException {
		try (PreparedStatement ps = conn.prepareStatement(String.format(
				method.formatStatement("alter table '%s' add column 'score_timestamp' BIGINT DEFAULT 0"),
				tablePrefix+board
		))) {
			ps.executeUpdate();
		} catch(SQLException e) {
			if(!isDuplicateColumnError(e)) throw e;
		}

		for(TimedType type : TimedType.values()) {
			String index = type == TimedType.ALLTIME ? "value" : type.lowerName()+"_delta";
			try {
				createRankingIndexes(conn, tablePrefix+board, index);
			} catch(SQLException e) {
				plugin.getLogger().log(Level.WARNING, "Unable to create optimized ranking index for " + board + ":", e);
			}
		}
	}

	private boolean isScoreTimestampColumnError(SQLException e) {
		String message = e.getMessage();
		return message != null && message.toLowerCase(Locale.ROOT).contains("score_timestamp");
	}

	private boolean isDuplicateColumnError(SQLException e) {
		String message = e.getMessage();
		if(message == null) return false;
		String lower = message.toLowerCase(Locale.ROOT);
		return lower.contains("duplicate") || lower.contains("already exists") || e.getErrorCode() == 1060 || e.getErrorCode() == 42121;
	}

	public boolean removePlayer(String board, String playerName) {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(REMOVE_PLAYER),
					 tablePrefix+board
			 ))) {
			ps.setString(1, playerName);
			ps.executeUpdate();
			return true;
		} catch (SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to remove player from board:", e);
			return false;
		}
	}

	public CustomKeyCleanupResult cleanupCustomKeyBoard(String board, Collection<OfflinePlayer> players, boolean delete) {
		CustomKeyBoard customKeyBoard = plugin.getCustomKeyBoards().get(board);
		if(customKeyBoard == null) {
			return CustomKeyCleanupResult.notCustomKeyBoard(board);
		}

		Set<String> currentEntryIds = new HashSet<>();
		int scannedPlayers = 0;
		int playersWithKeys = 0;

		for(OfflinePlayer player : players) {
			if(plugin.isShuttingDown()) break;
			scannedPlayers++;
			String entryId;
			try {
				entryId = customKeyBoard.resolveKey(player);
			} catch(Exception e) {
				plugin.getLogger().log(Level.WARNING, "Unable to resolve custom-key placeholder for " + player.getName() + ":", e);
				continue;
			}
			if(entryId == null) {
				removeCustomKeyMember(board, player);
				continue;
			}
			playersWithKeys++;
			currentEntryIds.add(entryId);
			updateCustomKeyMember(board, player, entryId);
		}

		int checkedRows = 0;
		int staleRows = 0;
		int removedRows = 0;
		try {
			for(DbRow row : getRows(board)) {
				if(plugin.isShuttingDown()) break;
				checkedRows++;
				if(currentEntryIds.contains(row.getId())) continue;
				staleRows++;
				if(delete && removeEntry(board, row.getId())) {
					removedRows++;
					plugin.getTopManager().invalidateEntry(row.getId(), board);
				}
			}
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to scan custom-key board " + board + " for cleanup:", e);
			return CustomKeyCleanupResult.error(board, scannedPlayers, playersWithKeys, currentEntryIds.size(), checkedRows, staleRows, removedRows);
		}

		return CustomKeyCleanupResult.success(board, scannedPlayers, playersWithKeys, currentEntryIds.size(), checkedRows, staleRows, removedRows);
	}

	public boolean removeCustomKeyEntry(String board, String entryId) {
		if(plugin.getCustomKeyBoards().get(board) == null) return false;

		boolean removed = removeEntry(board, entryId);
		removeCustomKeyMembersByEntry(board, entryId);
		if(removed) {
			plugin.getTopManager().invalidateEntry(entryId, board);
		}
		return removed;
	}

	private void createCustomKeyMembersTable() {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(method.formatStatement(String.format(
					 CREATE_CUSTOM_KEY_MEMBERS_TABLE.get(method.getName()),
					 customKeyMembersTable()
			 )))) {
			ps.executeUpdate();
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to create custom-key membership table:", e);
		}
	}

	private void updateCustomKeyMember(String board, OfflinePlayer player, String entryId) {
		String playerId = player.getUniqueId().toString();
		String previousEntryId = getCustomKeyMemberEntry(board, playerId);
		if(entryId.equals(previousEntryId)) return;

		try (Connection conn = method.getConnection();
			 PreparedStatement update = conn.prepareStatement(String.format(
					 method.formatStatement(UPDATE_CUSTOM_KEY_MEMBER),
					 customKeyMembersTable()
			 ))) {
			update.setString(1, entryId);
			update.setString(2, board);
			update.setString(3, playerId);

			int rowsChanged = update.executeUpdate();
			if(rowsChanged == 0) {
				try (PreparedStatement insert = conn.prepareStatement(String.format(
						method.formatStatement(INSERT_CUSTOM_KEY_MEMBER),
						customKeyMembersTable()
				))) {
					insert.setString(1, board);
					insert.setString(2, playerId);
					insert.setString(3, entryId);
					insert.executeUpdate();
				}
			}
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to update custom-key membership for " + player.getName() + ":", e);
			return;
		}

		deleteCustomEntryIfUnused(board, previousEntryId);
	}

	private void removeCustomKeyMember(String board, OfflinePlayer player) {
		String playerId = player.getUniqueId().toString();
		String previousEntryId = getCustomKeyMemberEntry(board, playerId);
		if(previousEntryId == null) return;

		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(REMOVE_CUSTOM_KEY_MEMBER),
					 customKeyMembersTable()
			 ))) {
			ps.setString(1, board);
			ps.setString(2, playerId);
			ps.executeUpdate();
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to remove custom-key membership for " + player.getName() + ":", e);
			return;
		}

		deleteCustomEntryIfUnused(board, previousEntryId);
	}

	private void removeCustomKeyMembersByEntry(String board, String entryId) {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(REMOVE_CUSTOM_KEY_MEMBERS_BY_ENTRY),
					 customKeyMembersTable()
			 ))) {
			ps.setString(1, board);
			ps.setString(2, entryId);
			ps.executeUpdate();
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to remove custom-key memberships for " + entryId + ":", e);
		}
	}

	private String getCustomKeyMemberEntry(String board, String playerId) {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(QUERY_CUSTOM_KEY_MEMBER),
					 customKeyMembersTable()
			 ))) {
			ps.setString(1, board);
			ps.setString(2, playerId);
			try (ResultSet rs = ps.executeQuery()) {
				if(!rs.next()) return null;
				return rs.getString(1);
			}
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to fetch custom-key membership:", e);
			return null;
		}
	}

	private void deleteCustomEntryIfUnused(String board, String entryId) {
		if(entryId == null) return;
		if(countCustomKeyMembers(board, entryId) > 0) return;

		if(removeEntry(board, entryId)) {
			plugin.getTopManager().invalidateEntry(entryId, board);
		}
	}

	private int countCustomKeyMembers(String board, String entryId) {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(COUNT_CUSTOM_KEY_MEMBERS),
					 customKeyMembersTable()
			 ))) {
			ps.setString(1, board);
			ps.setString(2, entryId);
			try (ResultSet rs = ps.executeQuery()) {
				if(!rs.next()) return 0;
				return rs.getInt(1);
			}
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to count custom-key memberships:", e);
			return 1;
		}
	}

	private boolean removeEntry(String board, String entryId) {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(REMOVE_ENTRY),
					 tablePrefix+board
		))) {
			ps.setString(1, entryId);
			return ps.executeUpdate() > 0;
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to remove custom-key entry from board:", e);
			return false;
		}
	}

	@SuppressWarnings("BooleanMethodIsAlwaysInverted")
	public boolean boardExists(String board) {
		return getBoards().contains(board);
	}

	public List<String> getBoards() {
		List<String> o = new ArrayList<>();

		for(String table : getDbTableList()) {
			if(table.indexOf(tablePrefix) != 0) continue;
			String name = table.substring(tablePrefix.length());
			if(isMetadataTable(name)) continue;
			o.add(name);
		}

		return o;
	}

	public List<String> getDbTableList() {
		List<String> b = new ArrayList<>();
		try (
			Connection conn = method.getConnection();
			Statement statement = conn.createStatement();
			ResultSet r = statement.executeQuery(
				method.formatStatement(
					LIST_TABLES.getOrDefault(method.getName(), "show tables;")
				)
			)
		) {
			while(r.next()) {
				String e = r.getString(1);
				if(e.indexOf(tablePrefix) != 0) continue;
				String name = e.substring(tablePrefix.length());
				if(isMetadataTable(name)) continue;
				b.add(e);
			}
		} catch(SQLException e) {
			plugin.getLogger().log(Level.WARNING, "Unable to get list of tables:", e);
		}
		return b;
	}

	private boolean isMetadataTable(String name) {
		return name.equals("extras") || name.equals(CUSTOM_KEY_MEMBERS_TABLE);
	}

	private String customKeyMembersTable() {
		return tablePrefix + CUSTOM_KEY_MEMBERS_TABLE;
	}

	public boolean removeBoard(String board) {
		if(!plugin.getTopManager().boardExists(board)) {
			plugin.getLogger().warning("Attempted to remove board that doesnt exist!");
			return false;
		}
		try {
			if(method instanceof SqliteMethod) {
				((SqliteMethod) method).newConnection();
			}
			try (Connection conn = method.getConnection();
				 PreparedStatement ps = conn.prepareStatement(String.format(
					method.formatStatement(DROP_TABLE),
					tablePrefix+board
			))) {
				ps.executeUpdate();
			}
			plugin.getTopManager().fetchBoards();
			plugin.getContextLoader().calculatePotentialContexts();
			if(plugin.getTopManager().boardExists(board)) {
				plugin.getLogger().warning("Attempted to remove a board, but it didnt get removed!");
				return false;
			}
			return true;
		} catch (SQLException e) {
			plugin.getLogger().log(Level.WARNING, "An error occurred while trying to remove a board:", e);
			return false;
		}
	}

	public void updatePlayerStats(OfflinePlayer player) {
		if(player instanceof Player && plugin.isWaitingForHuskSync((Player) player)) {
			return;
		}
		List<String> updatableBoards = plugin.getAConfig().getStringList("only-update");
		for(String b : plugin.getTopManager().getBoards()) {
			if(!updatableBoards.isEmpty() && !updatableBoards.contains(b)) continue;
			if(plugin.isShuttingDown()) return;
			if(player.isOnline()) {
				Player onlinePlayer = player.getPlayer();
				if(
						onlinePlayer != null &&
								plugin.getAConfig().getBoolean("enable-dontupdate-permission") &&
								onlinePlayer.hasPermission("ajleaderboards.dontupdate."+b)
				) continue;
			}
			// If this update isnt async, then dont run the event until it is async
			if(!Bukkit.isPrimaryThread()) {
				UpdatePlayerEvent updatePlayerEvent = new UpdatePlayerEvent(new BoardPlayer(b, player));
				Bukkit.getPluginManager().callEvent(updatePlayerEvent);
				if(updatePlayerEvent.isCancelled()) {
					Debug.info("Update for " + player.getName() + " on " + b + " was canceled by an event!");
					continue;
				}
			}
			updateStat(b, player);
		}

		boolean updateDebug = plugin.getAConfig().getBoolean("update-de-bug");

		for (String extra : plugin.getExtraManager().getExtras()) {
			String value;
			try {
				value = PlaceholderAPI.setPlaceholders(player, "%"+extra+"%");
			} catch(Exception e) {
				plugin.getLogger().log(Level.WARNING, "Placeholder %"+extra+"% threw an error for "+player.getName()+":", e);
				continue;
			}
			if(updateDebug) Debug.info("Got '"+value+"' from extra "+extra+" for "+player.getName());

			if(value.equals("%" + extra + "%")) {
				Debug.info("Extra " + extra + " returned itself! (for " + player.getName() + ") Skipping.");
				continue;
			}

			String cached = plugin.getTopManager().getCachedExtra(player.getUniqueId(), extra);
			if(cached != null && cached.equals(value)) {
				if(updateDebug) Debug.info("Skipping updating extra of "+player.getName()+" for "+extra+" because their cached score is the same as their current score");
				continue;
			}

			Runnable runnable = () -> plugin.getExtraManager().setExtra(player.getUniqueId(), extra, value);
			if(Bukkit.isPrimaryThread()) {
				plugin.getTopManager().submit(runnable);
			} else {
				runnable.run();
			}
		}
	}

	List<BoardPlayer> zeroPlayers = new CopyOnWriteArrayList<>();
	Set<String> zeroEntryIds = ConcurrentHashMap.newKeySet();

	public void updateStat(String board, OfflinePlayer player) {
		if(!plugin.getTopManager().boardExists(board)) {
			return;
		}
		boolean debug = plugin.getAConfig().getBoolean("update-de-bug");
		CustomKeyBoard customKeyBoard = plugin.getCustomKeyBoards().get(board);
		String outputraw;
		double output;
		String entryId;
		String entryName;
		String displayName;
		String prefix;
		String suffix;
		if(plugin.isShuttingDown()) return;
		try {
			if(customKeyBoard == null) {
				entryId = player.getUniqueId().toString();
				outputraw = PlaceholderAPI.setPlaceholders(player, "%"+alternatePlaceholders(board)+"%");
				entryName = player.getName();
				displayName = player.getName();
				if(player.isOnline()) {
					Player onlinePlayer = player.getPlayer();
					if(onlinePlayer != null) {
						displayName = onlinePlayer.getDisplayName();
					}
				}
				if(plugin.hasVault() && player instanceof Player && plugin.getAConfig().getBoolean("fetch-prefix-suffix-from-vault")) {
					prefix = plugin.getVaultChat().getPlayerPrefix((Player)player);
					suffix = plugin.getVaultChat().getPlayerSuffix((Player)player);
					if(prefix == null) {
						prefix = "";
						plugin.getLogger().warning("Got a null prefix for " + player.getName() + " from " + plugin.getVaultChat().getName());
					}
					if(suffix == null) {
						suffix = "";
						plugin.getLogger().warning("Got a null suffix for " + player.getName() + " from " + plugin.getVaultChat().getName());
					}
				} else {
					suffix = "";
					prefix = "";
				}
			} else {
				entryId = customKeyBoard.resolveKey(player);
				if(entryId == null) {
					if(debug) Debug.info("Skipping custom-key board " + board + " for " + player.getName() + " because the key placeholder was empty");
					Runnable cleanupTask = () -> removeCustomKeyMember(board, player);
					if(Bukkit.isPrimaryThread()) {
						plugin.getTopManager().submit(cleanupTask);
					} else {
						cleanupTask.run();
					}
					return;
				}
				outputraw = customKeyBoard.resolveValue(player);
				entryName = customKeyBoard.resolveName(player, entryId);
				displayName = entryName;
				prefix = "";
				suffix = "";
			}
			if(outputraw == null || outputraw.trim().isEmpty()) {
				if(debug) Debug.info("Placeholder for " + board + " returned empty for " + player.getName());
				return;
			}
			outputraw = outputraw
					.replaceAll(",", "");
			output = plugin.getPlaceholderFormatter().toDouble(outputraw, board);
			if(Double.isNaN(output)) throw new NumberFormatException("Placeholder returned NaN");
			if(Double.isInfinite(output)) throw new NumberFormatException("Placeholder returned Infinite");
		} catch(NumberFormatException e) {
			if(debug) Debug.info("Placeholder %"+board+"% for "+player.getName()+" returned a non-number! Ignoring it. Message: " + e);
			return;
		} catch(Exception e) {
			plugin.getLogger().log(Level.WARNING, "Placeholder %"+board+"% for player "+player.getName()+" threw an error:", e);
			return;
		}
		if(debug) Debug.info("Placeholder "+board+" for "+player.getName()+" returned "+output);

		boolean waitedUpdate = Bukkit.isPrimaryThread();

		String finalEntryId = entryId;
		String finalEntryName = entryName == null ? entryId : entryName;
		String finalDisplayName = displayName;
		String finalSuffix = suffix;
		String finalPrefix = prefix;
		boolean customEntry = customKeyBoard != null;
		Runnable updateTask = () -> {

			BoardPlayer boardPlayer = new BoardPlayer(board, player);

			if(waitedUpdate) {
				UpdatePlayerEvent updatePlayerEvent = new UpdatePlayerEvent(boardPlayer);
				Bukkit.getPluginManager().callEvent(updatePlayerEvent);
				if(updatePlayerEvent.isCancelled()) {
					Debug.info("Update for " + player.getName() + " on " + board + " was canceled by an event!");
					return;
				}
			}

			if(customEntry) {
				updateCustomKeyMember(board, player, finalEntryId);
			}

			StatEntry cached = plugin.getTopManager().getCachedStatEntry(finalEntryId, board, TimedType.ALLTIME, plugin.getAConfig().getBoolean("check-cache-on-update"));
			if(cached != null && cached.hasEntry() &&
					cached.getScore() == output &&
					cached.getPlayerDisplayName().equals(finalDisplayName) &&
					cached.getPrefix().equals(finalPrefix) &&
					cached.getSuffix().equals(finalSuffix)
			) {
				if(debug) Debug.info("Skipping updating of "+player.getName()+" for "+board+" because their cached score is the same as their current score");
				return;
			}

			if(plugin.getAConfig().getStringList("dont-add-zero").contains(board)) {
				if(output == 0) {
					Debug.info("Skipping " + player.getName() + " because they returned 0 for " + board + "(dont-add-zero)");
					return;
				}
			}

			if(plugin.getAConfig().getBoolean("require-zero-validation")) {
				String zeroEntryKey = board + "\u0000" + finalEntryId;
				if(output == 0 && !zeroEntryIds.contains(zeroEntryKey)) {
					zeroEntryIds.add(zeroEntryKey);
					Debug.info("Skipping "+player.getName()+" because they returned 0 for "+board);
					return;
				} else if(output == 0 && zeroEntryIds.contains(zeroEntryKey)) {
					Debug.info("Not skipping "+player.getName()+" because they still returned 0 for "+board);
				} else if(output != 0) {
					zeroEntryIds.remove(zeroEntryKey);
					zeroPlayers.remove(boardPlayer);
				}
			}

			Map<TimedType, Double> lastTotals = new HashMap<>();
			for(TimedType type : TimedType.values()) {
				if(type == TimedType.ALLTIME) continue;
				lastTotals.put(type, getLastTotal(board, finalEntryId, type));
			}


			if(debug) Debug.info("Updating "+player.getName()+" on board "+board+" with values v: "+output+" suffix: "+ finalSuffix +" prefix: "+ finalPrefix);
			try(Connection conn = method.getConnection()) {
				long scoreTimestamp = getScoreTimestamp(conn, board, finalEntryId, output);
				try(PreparedStatement statement = conn.prepareStatement(String.format(
						method.formatStatement(method.getName().equals("h2") ? INSERT_OR_UPDATE_PLAYER_H2 : INSERT_OR_UPDATE_PLAYER),
						tablePrefix+board
				))) {
					statement.setString(1, finalEntryId);
					statement.setDouble(2, output);
					statement.setLong(3, scoreTimestamp);
					statement.setString(4, finalEntryName);
					statement.setString(5, finalPrefix);
					statement.setString(6, finalSuffix);
					statement.setString(7, finalDisplayName);

					Map<TimedType, Double> timedTypeValues = new HashMap<>();
					timedTypeValues.put(TimedType.ALLTIME, output);

					int i = 7;
					for(TimedType type : TimedType.values()) {
						if(type == TimedType.ALLTIME) continue;
						long lastReset = plugin.getTopManager().getLastReset(board, type)*1000;
						if(plugin.isShuttingDown()) {
							return;
						}
						Double lastTotal = lastTotals.get(type);
						double lastTotalNumber = lastTotal == null ? output : lastTotal;
						double timedOut = output-lastTotalNumber;
						statement.setDouble(++i, timedOut); // delta
						statement.setDouble(++i, lastTotalNumber); // lasttotal
						statement.setLong(++i, lastReset == 0 ? System.currentTimeMillis() : lastReset); // timestamp
						timedTypeValues.put(type, timedOut);
					}
					if(!method.getName().equals("h2")) {
						statement.setDouble(++i, output);
						statement.setLong(++i, scoreTimestamp);
						statement.setString(++i, finalEntryName);
						statement.setString(++i, finalPrefix);
						statement.setString(++i, finalSuffix);
						statement.setString(++i, finalDisplayName);

						for(TimedType type : TimedType.values()) {
							if(type == TimedType.ALLTIME) continue;
							Double lastTotal = lastTotals.get(type);
							double lastTotalNumber = lastTotal == null ? output : lastTotal;
							double timedOut = output-lastTotalNumber;
							statement.setDouble(++i, timedOut);
						}
					}

					for (Map.Entry<TimedType, Double> timedTypeDoubleEntry : timedTypeValues.entrySet()) {
						TimedType type = timedTypeDoubleEntry.getKey();
						double timedOut = timedTypeDoubleEntry.getValue();

						StatEntry statEntry = plugin.getTopManager().getCachedStatEntry(finalEntryId, board, type, false);
						if(statEntry != null && finalEntryId.equals(statEntry.getEntryId())) {
							statEntry.changeScore(timedOut, finalPrefix, finalSuffix);
						}

						Integer position = plugin.getTopManager()
								.positionEntryCache.getOrDefault(finalEntryId, new HashMap<>())
								.get(new BoardType(board, type));
						if(position != null) {
							StatEntry stat = plugin.getTopManager().getCachedStat(new PositionBoardType(position, board, type), false);
							if(stat != null && finalEntryId.equals(stat.getEntryId())) {
								stat.changeScore(timedOut, finalPrefix, finalSuffix);
							}
						}
					}
					statement.executeUpdate();
				}

			} catch(SQLException e) {
				if(plugin.isShuttingDown()) return;
				plugin.getLogger().log(Level.WARNING, "Unable to update stat for " + (customEntry ? "custom entry" : "player") + ":", e);
			}
		};

		if(Bukkit.isPrimaryThread()) {
			plugin.getTopManager().submit(updateTask);
		} else {
			updateTask.run();
		}
	}

	public Double getLastTotal(String board, OfflinePlayer player, TimedType type) {
		return getLastTotal(board, player.getUniqueId().toString(), type);
	}

	private long getScoreTimestamp(Connection conn, String board, String entryId, double newValue) throws SQLException {
		long now = System.currentTimeMillis();
		try (PreparedStatement ps = conn.prepareStatement(String.format(
				method.formatStatement(QUERY_VALUE_AND_SCORE_TIMESTAMP),
				tablePrefix+board
		))) {
			ps.setString(1, entryId);
			try (ResultSet rs = ps.executeQuery()) {
				if(!rs.next()) {
					return now;
				}
				double oldValue = rs.getDouble(1);
				long oldTimestamp = rs.getLong(2);
				if(Double.compare(oldValue, newValue) == 0 && oldTimestamp > 0) {
					return oldTimestamp;
				}
				return now;
			}
		} catch(SQLException e) {
			if(isScoreTimestampColumnError(e)) {
				ensureScoreTimestampColumn(conn, board);
				return now;
			}
			throw e;
		}
	}

	public Double getLastTotal(String board, String entryId, TimedType type) {
		Double last = null;
		try (Connection conn = method.getConnection();
		     PreparedStatement ps = conn.prepareStatement(String.format(
					method.formatStatement(QUERY_LASTTOTAL),
					type.lowerName()+"_lasttotal",
					tablePrefix+board
			))) {
			ps.setString(1, entryId);
			try (ResultSet rs = ps.executeQuery()) {
				if(method instanceof MysqlMethod || method instanceof H2Method) {
					if (!rs.next()) {
						return last;
					}
				}
				last = rs.getDouble(1);
			}
		} catch(SQLException e) {
			String m = e.getMessage();
			if(m == null || m.contains("empty result set") || m.contains("ResultSet closed") || m.contains("[2000-")) return last;
			plugin.getLogger().log(Level.WARNING, "Unable to get last total for "+entryId+" on "+type+" of "+board, e);
		}

		return last;
	}

	public long getLastReset(String board, TimedType type) {
		long last = 0;
		try (Connection conn = method.getConnection();
		     PreparedStatement ps = conn.prepareStatement(String.format(
					method.formatStatement(QUERY_LASTRESET),
					type.lowerName()+"_timestamp",
					tablePrefix+board
			))) {
			try (ResultSet rs = ps.executeQuery()) {
				if(method instanceof MysqlMethod || method instanceof H2Method) {
					if (!rs.next()) {
						return last;
					}
				}
				last = rs.getLong(1);
			}
		} catch(SQLException e) {
			String m = e.getMessage();
			if(m == null || m.contains("empty result set") || m.contains("ResultSet closed") || m.contains("[2000-")) return last;
			plugin.getLogger().log(Level.WARNING, "Unable to get last reset for "+type+" of "+board, e);
		}

		return last;
	}

	public void reset(String board, TimedType type) throws ExecutionException, InterruptedException {
		if(!plugin.getTopManager().boardExists(board)) return;

		if(!plugin.getAConfig().getBoolean("update-stats")) return;

		List<String> updatableBoards = plugin.getAConfig().getStringList("only-update");
		if(!updatableBoards.isEmpty() && !updatableBoards.contains(board)) return;

		if(type.equals(TimedType.ALLTIME)) {
			throw new IllegalArgumentException("Cannot reset ALLTIME!");
		}

		Bukkit.getPluginManager().callEvent(new PreTimedTypeResetEvent(board, type));

		long startTime = System.currentTimeMillis();
		long newTime = Instant.now().toEpochMilli();
		Debug.info(board+" "+type+" "+Instant.ofEpochMilli(newTime).atOffset(ZoneOffset.UTC).format(DateTimeFormatter.RFC_1123_DATE_TIME)+" "+newTime);


		List<String> saveableTypes = plugin.getAConfig().getStringList("reset-save-types");
		if(saveableTypes.contains(type.toString()) || saveableTypes.contains("*")) {
			plugin.getResetSaver().save(board, type);
		}


		Debug.info("Resetting "+board+" "+type.lowerName()+" leaderboard");
		long lastReset = plugin.getTopManager().getLastReset(board, type)*1000L;
		if(plugin.isShuttingDown()) {
			return;
		}
		Debug.info("last: "+lastReset+" gap: "+(startTime - lastReset));
		String t = type.lowerName();
		try (Connection conn = method.getConnection();
		     PreparedStatement ps = conn.prepareStatement(String.format(
					method.formatStatement(QUERY_IDVALUE),
					tablePrefix+board
			));
		     ResultSet rs = ps.executeQuery()) {
			Map<String, Double> uuids = new HashMap<>();
			while(rs.next()) {
				uuids.put(rs.getString(1), rs.getDouble(2));
			}
			Partition<String> partition = Partition.ofSize(new ArrayList<>(uuids.keySet()), Math.max(uuids.size()/(int) Math.ceil(method.getMaxConnections()/2D), 1));
			Debug.info("Partition length: "+partition.size()+" uuids size: "+ uuids.size()+" partition chunk size: "+partition.getChunkSize());
			for(List<String> uuidPartition : partition) {
				if(plugin.isShuttingDown()) {
					return;
				}
				try (Connection con = method.getConnection()) {
					for(String idRaw : uuidPartition) {
						try (PreparedStatement p = con.prepareStatement(String.format(
								method.formatStatement(UPDATE_RESET),
								tablePrefix+board,
								t+"_lasttotal",
								t+"_delta",
								t+"_timestamp"
						))) {
							p.setDouble(1, uuids.get(idRaw));
							p.setDouble(2, 0);
							p.setLong(3, newTime);
							p.setString(4, idRaw);
							p.executeUpdate();
						}
					}
				} catch (SQLException e) {
					plugin.getLogger().log(Level.WARNING, "An error occurred while resetting "+type+" of "+board+":", e);
				}
			}
		} catch (SQLException e) {
			plugin.getLogger().log(Level.WARNING, "An error occurred while resetting "+type+" of "+board+":", e);
		}
		Debug.info("Reset of "+board+" "+type.lowerName()+" took "+(System.currentTimeMillis()-startTime)+"ms");
	}

	public void insertRows(String board, List<DbRow> rows) throws SQLException {
		try (Connection conn = method.getConnection()) {
			for(DbRow row : rows) {
				if(plugin.isShuttingDown()) {
					return;
				}
				try (PreparedStatement statement = conn.prepareStatement(String.format(
						method.formatStatement(INSERT_PLAYER),
						tablePrefix+board
				))) {
					statement.setString(1, row.getId());
					statement.setDouble(2, row.getValue());
					statement.setLong(3, row.getScoreTimestamp());
					statement.setString(4, row.getNamecache());
					statement.setString(5, row.getPrefixcache());
					statement.setString(6, row.getSuffixcache());
					statement.setString(7, row.getDisplaynamecache());
					int i = 7;
					for(TimedType type : TimedType.values()) {
						if(type == TimedType.ALLTIME) continue;
						statement.setDouble(++i, row.getDeltas().get(type));
						statement.setDouble(++i, row.getLastTotals().get(type));
						statement.setLong(++i, row.getTimestamps().get(type));
					}
					statement.executeUpdate();
				} catch(SQLException e) {
					String message = e.getMessage();
					if(message != null && (message.contains("23505") || message.contains("Duplicate entry") || message.contains("PRIMARY KEY constraint failed"))) {
						continue;
					}
					throw e;
				}
			}
		}
	}

	public List<DbRow> getRows(String board) throws SQLException {
		try (Connection conn = method.getConnection();
			 PreparedStatement ps = conn.prepareStatement(String.format(
					 method.formatStatement(QUERY_ALL),
					 tablePrefix+board
			 ));
			 ResultSet resultSet = ps.executeQuery()) {
			List<DbRow> out = new ArrayList<>();
			while(resultSet.next()) {
				out.add(new DbRow(resultSet));
			}
			return out;
		}
	}

	public CacheMethod getMethod() {
		return method;
	}

	private static final HashMap<String, String> altPlaceholders = new HashMap<String, String>() {{
		put("ajpk_stats_highscore", "ajpk_stats_highscore_nocache");
		put("ajtr_stats_wins", "ajtr_stats_wins_nocache");
		put("ajtr_stats_losses", "ajtr_stats_losses_nocache");
		put("ajtr_stats_gamesplayed", "ajtr_stats_gamesplayer_nocache");
	}};
	public static String alternatePlaceholders(String board) {
		return altPlaceholders.getOrDefault(board, board);
	}

	public String getTablePrefix() {
		return tablePrefix;
	}

	private String deltaBuilder() {
		StringBuilder deltaBuilder = new StringBuilder();
		for(TimedType t : TimedType.values()) {
			if(t == TimedType.ALLTIME) continue;
			deltaBuilder.append(q).append(t.lowerName()).append("_delta").append(q).append(",");
		}
		return deltaBuilder.deleteCharAt(deltaBuilder.length()-1).toString();
	}
	private String columnBuilder(String t) {
		String q = "'";
		StringBuilder columns = new StringBuilder();
		for(TimedType type : TimedType.values()) {
			if(type == TimedType.ALLTIME) continue;
			columns
					.append(",\n").append(q).append(type.lowerName()).append("_delta").append(q).append(" ").append(t)
					.append(",\n").append(q).append(type.lowerName()).append("_lasttotal").append(q).append(" ").append(t)
					.append(",\n").append(q).append(type.lowerName()).append("_timestamp").append(q).append(" ").append(t);
		}
		return columns.toString();
	}
	private String qBuilder() {
		StringBuilder addQs = new StringBuilder();
		for(TimedType type : TimedType.values()) {
			if(type == TimedType.ALLTIME) continue;
			addQs.append(", ?").append(", ?").append(", ?");
		}
		return addQs.toString();
	}

	private String tableBuilder() {
		StringBuilder addTables = new StringBuilder();
		for(TimedType type : TimedType.values()) {
			if(type == TimedType.ALLTIME) continue;
			String name = type.lowerName();
			addTables
					.append(", ").append(name).append("_delta")
					.append(", ").append(name).append("_lasttotal")
					.append(", ").append(name).append("_timestamp");
		}
		return addTables.toString();
	}

	private String updateBuilder() {
		StringBuilder addUpdates = new StringBuilder();
		for(TimedType type : TimedType.values()) {
			if(type == TimedType.ALLTIME) continue;
			String name = type.lowerName();
			addUpdates
					.append(", ").append(name).append("_delta").append("=?");
		}
		return addUpdates.toString();
	}

	Map<String, Integer> dataSortByIndexes = new ConcurrentHashMap<>();
	private StatEntry processData(ResultSet r, String sortBy, int position, String board, TimedType type) throws SQLException {
		String uuidRaw = null;
		double value = -1;
		String name = "-Unknown-";
		String displayName = name;
		String prefix = "";
		String suffix = "";
		if(method instanceof MysqlMethod || method instanceof H2Method) {
			r.next();
		}
		try {
			uuidRaw = r.getString(1);
			name = r.getString(4);
			prefix = r.getString(5);
			suffix = r.getString(6);
			displayName = r.getString(7);
			value = r.getDouble(dataSortByIndexes.computeIfAbsent(sortBy,
					k -> {
						try {
							Debug.info("Calculating (process) column for "+sortBy);
							return r.findColumn(sortBy);
						} catch (SQLException e) {
							plugin.getLogger().log(Level.SEVERE, "Error while finding a column for "+sortBy, e);
							return -1;
						}
					}
			));
		} catch(SQLException e) {
			String message = e.getMessage();
			if(message == null ||
					(!message.contains("ResultSet closed") &&
							!message.contains("empty result set") &&
							!message.contains("[2000-")
			)) {
				throw e;
			}
		}
		if(name == null) name = "-Unknown";
		r.close();

		if(prefix == null) prefix = "";
		if(suffix == null) suffix = "";
		if(displayName == null) displayName = name;

		if(uuidRaw == null) {
			return StatEntry.noData(plugin, position, board, type);
		} else {
			return new StatEntry(position, board, prefix, name, displayName, uuidRaw, parseUuid(uuidRaw), suffix, value, type);
		}
	}

	private UUID parseUuid(String raw) {
		if(raw == null) return null;
		try {
			return UUID.fromString(raw);
		} catch(IllegalArgumentException ignored) {
			return null;
		}
	}

	/**
	 * Cleans a player from some variables to prevent memory leaks.
	 * Should only be called when the player logs out
	 * @param player the player to remove
	 */
	public void cleanPlayer(Player player) {
		zeroPlayers.removeIf(boardPlayer -> boardPlayer.getPlayer().equals(player));
		plugin.getTopManager().positionPlayerCache.remove(player.getUniqueId());
		plugin.getTopManager().positionEntryCache.remove(player.getUniqueId().toString());
	}

	public List<String> getNonExistantBoards() {
		return nonExistantBoards;
	}

	public static class CustomKeyCleanupResult {
		private final String board;
		private final boolean customKeyBoard;
		private final boolean error;
		private final int scannedPlayers;
		private final int playersWithKeys;
		private final int currentEntries;
		private final int checkedRows;
		private final int staleRows;
		private final int removedRows;

		private CustomKeyCleanupResult(
				String board,
				boolean customKeyBoard,
				boolean error,
				int scannedPlayers,
				int playersWithKeys,
				int currentEntries,
				int checkedRows,
				int staleRows,
				int removedRows
		) {
			this.board = board;
			this.customKeyBoard = customKeyBoard;
			this.error = error;
			this.scannedPlayers = scannedPlayers;
			this.playersWithKeys = playersWithKeys;
			this.currentEntries = currentEntries;
			this.checkedRows = checkedRows;
			this.staleRows = staleRows;
			this.removedRows = removedRows;
		}

		public static CustomKeyCleanupResult notCustomKeyBoard(String board) {
			return new CustomKeyCleanupResult(board, false, false, 0, 0, 0, 0, 0, 0);
		}

		public static CustomKeyCleanupResult error(String board, int scannedPlayers, int playersWithKeys, int currentEntries, int checkedRows, int staleRows, int removedRows) {
			return new CustomKeyCleanupResult(board, true, true, scannedPlayers, playersWithKeys, currentEntries, checkedRows, staleRows, removedRows);
		}

		public static CustomKeyCleanupResult success(String board, int scannedPlayers, int playersWithKeys, int currentEntries, int checkedRows, int staleRows, int removedRows) {
			return new CustomKeyCleanupResult(board, true, false, scannedPlayers, playersWithKeys, currentEntries, checkedRows, staleRows, removedRows);
		}

		public String getBoard() {
			return board;
		}

		public boolean isCustomKeyBoard() {
			return customKeyBoard;
		}

		public boolean isError() {
			return error;
		}

		public int getScannedPlayers() {
			return scannedPlayers;
		}

		public int getPlayersWithKeys() {
			return playersWithKeys;
		}

		public int getCurrentEntries() {
			return currentEntries;
		}

		public int getCheckedRows() {
			return checkedRows;
		}

		public int getStaleRows() {
			return staleRows;
		}

		public int getRemovedRows() {
			return removedRows;
		}
	}
}
