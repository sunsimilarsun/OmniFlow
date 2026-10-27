import 'ai_context.dart';

const aiDefaultBaseUrl = 'https://api.openai.com/v1';

class AiModelSettings {
  const AiModelSettings({
    this.baseUrl = aiDefaultBaseUrl,
    this.model = 'gpt-4.1-mini',
    this.temperature = 0.7,
    this.maxTokens = 1024,
    this.timeoutSeconds = 60,
  });

  final String baseUrl;
  final String model;
  final double temperature;
  final int maxTokens;
  /// Inactivity timeout while streaming, and each connection/response stage.
  final int timeoutSeconds;

  String? validate({bool allowLoopbackHttpForTests = false}) {
    final url = Uri.tryParse(baseUrl.trim());
    if (url == null || !url.hasAuthority || url.host.isEmpty ||
        url.userInfo.isNotEmpty || url.hasQuery || url.hasFragment ||
        (url.scheme != 'https' && !(allowLoopbackHttpForTests &&
          url.scheme == 'http' && (url.host == 'localhost' ||
            url.host == '127.0.0.1' || url.host == '::1')))) {
      return 'API 地址必须是无账号、无查询参数的 HTTPS URL';
    }
    if (baseUrl.length > 2048 || model.trim().isEmpty ||
        model.trim().length > 128 || model.contains(RegExp(r'[\r\n]'))) {
      return '模型名称或 API 地址无效';
    }
    if (!temperature.isFinite || temperature < 0 || temperature > 2 ||
        maxTokens < 1 || maxTokens > 32768 ||
        timeoutSeconds < 5 || timeoutSeconds > 300) {
      return '采样参数、输出长度或超时时间超出允许范围';
    }
    return null;
  }

  Uri endpoint({bool allowLoopbackHttpForTests = false}) {
    final error = validate(allowLoopbackHttpForTests: allowLoopbackHttpForTests);
    if (error != null) throw FormatException(error);
    final url = Uri.parse(baseUrl.trim());
    var path = url.path.replaceFirst(RegExp(r'/+$'), '');
    if (!path.endsWith('/chat/completions')) {
      if (path.isEmpty) path = '/v1';
      path += '/chat/completions';
    }
    return url.replace(path: path, query: null, fragment: null);
  }

  AiModelSettings copyWith({
    String? baseUrl, String? model, double? temperature, int? maxTokens,
    int? timeoutSeconds,
  }) => AiModelSettings(
    baseUrl: baseUrl ?? this.baseUrl, model: model ?? this.model,
    temperature: temperature ?? this.temperature,
    maxTokens: maxTokens ?? this.maxTokens,
    timeoutSeconds: timeoutSeconds ?? this.timeoutSeconds,
  );

  Map<String, Object?> toJson() => {
    'baseUrl': baseUrl, 'model': model, 'temperature': temperature,
    'maxTokens': maxTokens, 'timeoutSeconds': timeoutSeconds,
  };

  factory AiModelSettings.fromJson(Object? json) {
    if (json is! Map) throw const FormatException('Invalid AI settings');
    final baseUrl = json['baseUrl'];
    final model = json['model'];
    final temp = json['temperature'];
    final tokens = json['maxTokens'];
    final timeout = json['timeoutSeconds'];
    if (baseUrl is! String || model is! String || temp is! num ||
        tokens is! int || timeout is! int) {
      throw const FormatException('Invalid AI settings fields');
    }
    final parsed = AiModelSettings(
      baseUrl: baseUrl, model: model, temperature: temp.toDouble(),
      maxTokens: tokens, timeoutSeconds: timeout,
    );
    if (parsed.validate() != null) {
      throw const FormatException('Invalid persisted AI settings');
    }
    return parsed;
  }
}

enum AiRole { user, assistant }
enum AiMessageState { complete, streaming, interrupted, failed }

class AiChatMessage {
  const AiChatMessage({
    required this.id,
    required this.role,
    required this.content,
    this.state = AiMessageState.complete,
    this.contexts = const [],
  });

  final String id;
  final AiRole role;
  final String content;
  final AiMessageState state;
  final List<AiChatContext> contexts;

  AiChatMessage copyWith({String? content, AiMessageState? state}) =>
      AiChatMessage(
        id: id, role: role, content: content ?? this.content,
        state: state ?? this.state, contexts: contexts,
      );

  Map<String, Object?> toJson() => {
    'id': id, 'role': role.name, 'content': content, 'state': state.name,
    'contexts': contexts.map((c) => c.toJson()).toList(),
  };

  factory AiChatMessage.fromJson(Object? json) {
    if (json is! Map) throw const FormatException('Invalid AI message');
    final id = json['id'], role = json['role'], content = json['content'];
    final state = json['state'];
    final contexts = json['contexts'];
    if (id is! String || id.isEmpty || id.length > 100 ||
        content is! String || content.length > 120000 ||
        contexts is! List || contexts.length > 8) {
      throw const FormatException('Invalid AI message fields');
    }
    final parsedRole = AiRole.values.where((v) => v.name == role).firstOrNull;
    final parsedState = AiMessageState.values
        .where((v) => v.name == state).firstOrNull;
    if (parsedRole == null || parsedState == null) {
      throw const FormatException('Invalid AI message role/state');
    }
    return AiChatMessage(
      id: id,
      role: parsedRole,
      content: content,
      // A killed process cannot resume an old HTTP stream.
      state: parsedState == AiMessageState.streaming
          ? AiMessageState.interrupted : parsedState,
      contexts: contexts.map(AiChatContext.fromJson).toList(growable: false),
    );
  }

  String get wireContent {
    if (contexts.isEmpty) return content;
    return contexts.map((item) => item.asPromptFragment()).join('\n\n') +
        '\n\n[用户问题]\n' + content;
  }
}

class AiConversation {
  const AiConversation({
    required this.id,
    required this.title,
    required this.updatedAt,
    required this.messages,
  });

  final String id;
  final String title;
  final DateTime updatedAt;
  final List<AiChatMessage> messages;

  AiConversation copyWith({String? title, DateTime? updatedAt,
      List<AiChatMessage>? messages}) => AiConversation(
    id: id, title: title ?? this.title,
    updatedAt: updatedAt ?? this.updatedAt, messages: messages ?? this.messages,
  );

  Map<String, Object?> toJson() => {
    'id': id, 'title': title, 'updatedAt': updatedAt.toIso8601String(),
    'messages': messages.map((m) => m.toJson()).toList(),
  };

  factory AiConversation.fromJson(Object? json) {
    if (json is! Map) throw const FormatException('Invalid AI conversation');
    final id = json['id'], title = json['title'];
    final time = json['updatedAt'], messages = json['messages'];
    if (id is! String || id.isEmpty || id.length > 100 ||
        title is! String || title.length > 120 ||
        time is! String || messages is! List || messages.length > 600) {
      throw const FormatException('Invalid AI conversation fields');
    }
    final updatedAt = DateTime.tryParse(time);
    if (updatedAt == null) throw const FormatException('Invalid AI timestamp');
    return AiConversation(
      id: id, title: title, updatedAt: updatedAt,
      messages: messages.map(AiChatMessage.fromJson).toList(growable: false),
    );
  }
}

class AiChatData {
  const AiChatData({
    this.settings = const AiModelSettings(),
    this.activeConversationId,
    this.conversations = const [],
  });

  final AiModelSettings settings;
  final String? activeConversationId;
  final List<AiConversation> conversations;

  AiChatData copyWith({AiModelSettings? settings, String? activeConversationId,
      bool clearActive = false, List<AiConversation>? conversations}) =>
      AiChatData(
        settings: settings ?? this.settings,
        activeConversationId: clearActive ? null :
            (activeConversationId ?? this.activeConversationId),
        conversations: conversations ?? this.conversations,
      );

  Map<String, Object?> toJson() => {
    'schemaVersion': 1,
    'settings': settings.toJson(),
    'activeConversationId': activeConversationId,
    'conversations': conversations.map((c) => c.toJson()).toList(),
  };

  factory AiChatData.fromJson(Object? json) {
    if (json is! Map || json['schemaVersion'] != 1 ||
        json['conversations'] is! List) {
      throw const FormatException('Unsupported AI history schema');
    }
    final entries = json['conversations'] as List;
    if (entries.length > 80) {
      throw const FormatException('AI history exceeds limit');
    }
    final conversations = entries.map(AiConversation.fromJson).toList();
    final ids = conversations.map((c) => c.id).toSet();
    if (ids.length != conversations.length) {
      throw const FormatException('Duplicate AI conversation IDs');
    }
    final active = json['activeConversationId'];
    if (active != null && active is! String) {
      throw const FormatException('Invalid active conversation ID');
    }
    return AiChatData(
      settings: AiModelSettings.fromJson(json['settings']),
      activeConversationId: active is String && ids.contains(active)
          ? active : null,
      conversations: conversations,
    );
  }
}
